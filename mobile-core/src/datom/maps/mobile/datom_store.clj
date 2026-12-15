(ns datom.maps.mobile.datom-store
  "Embedded durable datom store built ON datom.world's dao.space engine.

  Vendored verbatim under vendor/dao-space (see NOTICE.md).  Engine pieces:
    dao.space.transact/prepare-tx   tx-data -> canonical d5 datoms [e a v t m]
                                    (cardinality-one implicit retractions,
                                    tempids, unique checks), t monotonic
    dao.space.query/relation+current+q+match  current-state interpreter
                                    (greatest t per [e a v], retractions
                                    removed) + Datalog / positional queries
    dao.space.query.datomic/q       Datomic-Client call shape (q query & args)
    dao.space.store/open            durable directory: content.jing + HEAD +
                                    lock; :recovery :datoms on open
    dao.jing/materialize!           content-addressed put of a d5 snapshot

  Entity ids are integers >= 16 (dao.datom/first-user-id).  Attributes are
  namespaced keywords (:shop/name, :shop/price, :order/status ...).  The wire
  API speaks strings (\"shop/name\") and this adapter converts.

  Persistence choice: the CURRENT-STATE d5 datom vector (as computed by
  dao.space.query/current) is materialized as one payload into the
  dao.space.store content log (content.jing) and HEAD is atomically replaced
  naming that snapshot address.  Open = dao.space.store/open; :recovery :datoms
  is the snapshot, wrapped in dao.space.query/relation for all queries.
  (Full snapshot per tx is O(n) but crash-safe: HEAD moves only after the
  payload is fsync'd; [e a v t m] history is preserved as the latest t per
  fact.)

  Public API:
    (open-store! {:dir path}) -> {:dir :tx :count :head}
    (transact! tx-data)       -> {:tx n :head sha256-.. :count k}
      tx-data: entity maps {:db/id 16 :shop/name \"Pho\" ...} or raw
      [e a v] rows (attr string or keyword) or a mix
    (retract! e a v)          -> {:tx n :head .. :count k}   (:db/retract)
    (entity->map e) (entity-attr e a) (all-entities)
    (eavt-query {:entity e :attr a :value v}) (scan prefix attr)
    (query q & args)          Datalog via dao.space.query.datomic/q
    (fold datoms) (head) (log-count) (current-tx) (close-store!)
    (d5-doc e)                datom.world/d5 document map"
  (:require [clojure.string :as str]
            [dao.datom :as datom]
            [dao.jing :as jing]
            [dao.space.query :as q]
            [dao.space.query.datomic :as dq]
            [dao.space.store :as store]
            [dao.space.transact :as tx])
  (:import [java.security MessageDigest]))

(def d5-protocol "datom.world/d5")
(defonce db (atom nil)) ;; {:dir :store :datoms :next-t :head}

;; ---------------------------------------------------------------------------
;; wire <-> dao.space conversion
;; ---------------------------------------------------------------------------

(defn- to-attr
  "\"shop/name\" or :shop/name -> :shop/name (a namespace is required)."
  [a]
  (cond
    (keyword? a) a
    (string? a) (let [a (if (str/starts-with? a ":") (subs a 1) a)
                      i (str/index-of a "/")]
                  (if i (keyword (subs a 0 i) (subs a (inc i))) (keyword "db" a)))
    :else (throw (ex-info "attr must be a namespaced string/keyword" {:attr a}))))

(defn- attr->str [a]
  (if (keyword? a)
    (if-let [ns (namespace a)] (str ns "/" (name a)) (name a))
    (str a)))

(declare current-rows eid-of)

(defn- name->eid
  "Map of string entity name (:entity/name) -> integer id in the current state."
  []
  (into {} (for [d (current-rows) :when (= :entity/name (nth d 1))] [(str (nth d 2)) (nth d 0)])))

(def list-key :dao/list)

(defn- to-val
  "Wire value -> dao.space value: string-keyed maps become keyword-keyed;
  a sequential value is WRAPPED as {:dao/list [...]} because dao.space's
  prepare-tx reads a sequential v as a cardinality-many expansion (one datom
  per element) — wrapping keeps lists as one value.  Scalars pass through.
  from-val unwraps."
  [v]
  (cond
    (map? v) (into {} (for [[k x] v] [(if (keyword? k) k (keyword (str k))) (to-val x)]))
    (and (sequential? v) (not (string? v))) {list-key (mapv to-val v)}
    :else v))

(defn- from-val
  "dao.space value -> JSON-friendly wire value (keywords -> \"ns/name\";
  {:dao/list [...]} -> [...])."
  [v]
  (cond
    (keyword? v) (attr->str v)
    (and (map? v) (= #{list-key} (set (keys v)))) (mapv from-val (get v list-key))
    (map? v) (into {} (for [[k x] v] [(attr->str k) (from-val x)]))
    (and (sequential? v) (not (string? v))) (mapv from-val v)
    :else v))

(defn- row->op-unused [row] nil)

(declare current-rows eid-of)

(defn- known-attrs
  "Attr keywords already registered (have a :db/ident) in the current state."
  []
  (set (for [d (current-rows) :when (= :db/ident (nth d 1))] (nth d 2))))

(defn- resolve-tx
  "Normalize tx-items against state s.  Returns {:ops [op...] :reg {name id}
  :next-eid n}.  String entity names resolve via :entity/name; an unknown
  string name gets a fresh integer id (reg grows) and a {:db/id id
  :entity/name nm} op so the name survives reload."
  [s tx-items]
  (let [known (atom (known-attrs))
        cur-reg (name->eid)
        reg (atom cur-reg)
        used0 (set (for [d (:datoms s)] (nth d 0)))
        cursor (atom (max datom/first-user-id (long (or (:next-eid s) datom/first-user-id))))
        fresh (fn []
                (loop [i @cursor]
                  (if (or (contains? used0 i) (some #(= i %) (vals @reg)))
                    (do (reset! cursor (inc i)) (recur (inc i)))
                    (do (reset! cursor (inc i)) i))))
        numeric? (fn [nm] (boolean (re-matches #"-?[0-9]+" nm)))
        resolve-e (fn [e]
                    (cond
                      (integer? e) (long e)
                      (string? e)
                      (let [nm (str/trim e)]
                        (if (numeric? nm)
                          (Long/parseLong nm)
                          (or (get @reg nm)
                              (let [id (fresh)] (swap! reg assoc nm id) id))))
                      :else (throw (ex-info "entity must be an integer id or a string name" {:entity e}))))
        name-op (fn [e0]
                  (when (and (string? e0) (not (numeric? (str/trim e0))))
                    (let [nm (str/trim e0) id (get @reg nm)]
                      (when (not (contains? cur-reg nm))
                        {:db/id id :entity/name nm}))))
        attr-op (fn [e a v]
                  (let [a (to-attr a)]
                    {:db/id e a (to-val v)}))
        ;; schema registration: each attribute gets its own schema entity
        ;; carrying :db/ident <attr> — NOT the data entity (cardinality-one
        ;; :db/ident on a data entity would retract every earlier attr ident
        ;; whenever a new attr appears on that entity).
        ident-op (fn [a]
                   (let [a (to-attr a)]
                     (when (not (contains? @known a))
                       (swap! known conj a)
                       (let [nm (str "attr:" (attr->str a))
                             sid (or (get @reg nm)
                                     (let [id (fresh)]
                                       (swap! reg assoc nm id) id))]
                         {:db/id sid :db/ident a}))))
        ops (vec (mapcat (fn [item]
                   (cond
                     (map? item)
                     (let [e0 (or (:db/id item) (get item "db/id"))
                           e (resolve-e e0)
                           attrs (dissoc item :db/id "db/id")]
                       (concat (when-let [nd (name-op e0)] [nd])
                               (mapcat (fn [[a v]] [(ident-op a) (attr-op e a v)]) attrs)))
                     (and (sequential? item) (>= (count item) 3))
                     (let [e0 (nth item 0) e (resolve-e e0) a (nth item 1) v (nth item 2)]
                       (concat (when-let [nd (name-op e0)] [nd])
                               [(ident-op a) (attr-op e a v)]))
                     :else (throw (ex-info "tx item must be an entity map or [e a v]" {:item item}))))
                 tx-items))
        ops (vec (remove nil? ops))]
    {:ops ops
     :reg (into {} (filter (fn [[nm _]] (not (contains? cur-reg nm))) @reg))
     :next-eid @cursor}))


;; ---------------------------------------------------------------------------
;; view helpers
;; ---------------------------------------------------------------------------

(defn- st [] (or @db (throw (ex-info "store not open: call (open-store! {:dir ..})" {}))))
(defn- rel-of [datoms] (q/relation datoms))
(defn- view [] (q/current (rel-of (:datoms (st)))))
(defn- current-rows-of [datoms] (vec (q/rows (q/current (rel-of datoms)))))
(defn- current-rows [] (current-rows-of (:datoms (st)))) ;; [e a v] current-state triples

(defn- head-str [datoms]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (str "sha256-" (apply str (map #(format "%02x" (bit-and (int %) 0xff))
                                    (.digest md (.getBytes (pr-str (vec datoms)) "UTF-8")))))))

(def ^:private head-file-name "datom-store.head")

(defn- persist!
  "Write the datom vector as a content-addressed payload into the
  dao.space.store content log (dao.jing/materialize!) and atomically replace
  <dir>/datom-store.head with {:address addr}.  Returns addr.
  (dao.space.store/HEAD stays unused: it validates a covered-index manifest.)"
  [s datoms]
  (let [h (:store s)
        addr (jing/materialize! h (vec datoms))
        tmp (java.io.File. ^String (:dir s) (str head-file-name ".tmp." (System/nanoTime)))
        f (java.io.File. ^String (:dir s) head-file-name)]
    (spit tmp (pr-str {:address addr :count (count datoms)}) :encoding "UTF-8")
    (java.nio.file.Files/move (.toPath tmp) (.toPath f)
      (into-array java.nio.file.CopyOption
        [java.nio.file.StandardCopyOption/REPLACE_EXISTING
         java.nio.file.StandardCopyOption/ATOMIC_MOVE]))
    addr))

(defn- read-snapshot
  "Read the persisted datom vector named by <dir>/datom-store.head.
  Returns [] for an empty store."
  [h dir]
  (let [f (java.io.File. ^String dir head-file-name)]
    (if (.exists f)
      (let [addr (:address (clojure.edn/read-string (slurp f :encoding "UTF-8")))
            v (jing/get h addr ::missing)]
        (when (= ::missing v)
          (throw (ex-info "datom-store.head names a missing payload" {:address addr :dir dir})))
        (vec v))
      [])))

;; ---------------------------------------------------------------------------
;; lifecycle
;; ---------------------------------------------------------------------------

(defn open-store!
  "Open/create the durable store at :dir (replays the saved snapshot through
  dao.space.store/open).  Returns {:dir :tx :count :head}."
  [{:keys [dir]}]
  (when @db (try (store/close! (:store @db)) (catch Exception _ nil)))
  (let [h (store/open (str dir))
        datoms (read-snapshot h (str dir))
        max-t (reduce (fn [mx d] (max mx (long (nth d 3 0)))) 0 datoms)
        max-e (reduce (fn [mx d] (max mx (long (if (integer? (nth d 0)) (nth d 0) 0)))) 0 datoms)
        s {:dir (str dir) :store h :datoms datoms
           :next-t (inc max-t)
           :next-eid (max datom/first-user-id (inc max-e))
           :head (head-str (current-rows-of datoms))}]
    (reset! db s)
    {:dir (:dir s) :tx max-t :count (count datoms) :head (:head s)}))

(defn close-store! [] (when-let [s @db] (try (store/close! (:store s)) (catch Exception _ nil))) (reset! db nil))
(defn head [] (:head (st)))
(defn log-count [] (count (:datoms (st))))
(defn current-tx [] (dec (long (:next-t (st)))))

;; ---------------------------------------------------------------------------
;; transact / retract
;; ---------------------------------------------------------------------------

(defn- commit!
  "Run prepare-tx on the current base with tx-data, write the resulting
  current-state snapshot, swap state.  Returns {:tx :head :count}."
  [s txd]
  (let [res (tx/prepare-tx {:base-datoms (:datoms s) :tx-data txd
                            :next-t (:next-t s) :next-eid (:next-eid s)})
        hist (vec (into (:datoms s) (:datoms res)))
        max-e (reduce (fn [mx d] (max mx (long (if (integer? (nth d 0)) (nth d 0) 0)))) 0 (:datoms res))
        cur (current-rows-of hist)]
    (persist! s hist)
    (let [s' (assoc s :datoms hist :next-t (:next-t res)
                    :next-eid (max (:next-eid res) (if (pos? max-e) (inc max-e) datom/first-user-id))
                    :head (head-str cur))]
      (reset! db s')
      {:tx (dec (long (:next-t res))) :head (:head s') :count (count cur)})))

(defn- current-value
  "Current folded value of (eid, attr) in state s, or ::none (answered by
  dao.space's current interpreter, so retractions are honoured)."
  [s eid attr-kw]
  (let [v (q/match (q/current (q/relation (:datoms s))) [eid attr-kw '_])]
    (if (seq v) (nth (first v) 2) ::none)))

(defn- op-attr [op]
  "The keyword attribute of an op map, or nil for non-assignment ops."
  (if-let [id (:db/ident op)]
    (when (some? (get op id)) id)
    (first (filter #(and (keyword? %) (not= :db/id %)) (keys op)))))

(defn- drop-noop-asserts
  "Drop assignment ops whose value already equals the current state value
  for (e,a): dao.space's implicit cardinality-one retraction would emit a
  retraction of the same [e a v] at the same t as the re-assert, which the
  d5 relation refuses as conflicting m.  The value is unchanged, so the op
  is a no-op.  :db/ident registration ops for already-known attrs also drop."
  [s ops]
  (let [known (known-attrs)]
    (vec (for [op ops
               :let [a (op-attr op) v (when a (get op a))]
               :when (or (nil? a)
                         (when (:db/ident op) (not (contains? known a)))
                         (not (and (not= ::none (current-value s (:db/id op) a))
                                   (= (current-value s (:db/id op) a) v))))]
           op))))

(defn transact!
  "Transact tx-data as one dao.space.transact/prepare-tx tx.  Accepts entity
  maps {:db/id 16 :shop/name \"Pho\" ...} (or {:db/id \"shop:pho\" ...}),
  and/or raw [e a v] rows (attr as \"shop/name\" or :shop/name; e as integer
  or string entity name).  String entity names are registered via the
  :entity/name attr so name->id mapping survives reload.  Ops asserting a
  value already equal to the current state are dropped (no-op).
  Returns {:tx t :head sha256-.. :count k}."
  ([tx-items]
   (let [s (st)
         items (if (map? tx-items) [tx-items] tx-items)
         {:keys [ops reg next-eid]} (resolve-tx s items)
         ops (drop-noop-asserts s ops)
         s (assoc s :next-eid (max (long (:next-eid s)) (long next-eid)))]
     (if (empty? ops)
       {:tx (current-tx) :head (:head s) :count (count (current-rows-of (:datoms s)))}
       (commit! s ops))))
  ([tx-items _tx-opt] (transact! tx-items)))

(defn transact-datoms!
  "Alias of transact! for raw [e a v] rows."
  [datoms] (transact! datoms))

(defn retract!
  "Retract (e, a, v) in its own tx via dao.space's explicit :db/retract datom
  (m = 0, dao.datom/reserved).  When v is nil the CURRENT value of (e,a) is
  retracted (wire clients send v:null for an attr-level delete).
  Returns {:tx t :head .. :count k}."
  [e a v]
  (let [s (st)
        eid (or (eid-of e) (throw (ex-info "unknown entity" {:entity e})))
        ak (to-attr a)
        v (if (nil? v) (let [cv (current-value s eid ak)] (when (not= ::none cv) cv)) (to-val v))
        t (long (:next-t s))
        rd [eid ak v t (get datom/reserved :db/retract)]
        hist (vec (conj (:datoms s) rd))
        cur (current-rows-of hist)]
    (persist! s hist)
    (let [s' (assoc s :datoms hist :next-t (inc t) :head (head-str cur))]
      (reset! db s')
      {:tx t :head (:head s') :count (count cur)})))

;; ---------------------------------------------------------------------------
;; queries (all answered by dao.space.query over the current-state relation)
;; ---------------------------------------------------------------------------

(defn- eid-of
  "Resolve e (integer, numeric string, or string entity name) to an integer
  id in the current state; nil when a name is unknown."
  [e]
  (cond
    (integer? e) (long e)
    (string? e) (let [nm (str/trim e)]
                  (if-let [n (try (Long/parseLong nm) (catch Exception _ nil))]
                    n
                    (get (name->eid) nm)))
    :else nil))

(defn- name-of
  "String name for integer eid from the :entity/name registry (nil when the
  entity has no name — e.g. created with an integer id only)."
  [eid]
  (some (fn [d] (when (and (= :entity/name (nth d 1)) (= eid (nth d 0))) (str (nth d 2))))
        (current-rows)))

(defn entity->map
  "Current folded {attr: value} map for entity e (integer id or string
  entity name); {} when unknown."
  [e]
  (let [eid (eid-of e)]
    (if (nil? eid)
      {}
      (into {} (for [d (current-rows)
                     :when (= eid (nth d 0))
                     :when (not= (attr->str (nth d 1)) "db/ident")]
                 [(attr->str (nth d 1)) (from-val (nth d 2))])))))

(defn entity-attr
  "Current folded value of (e, attr), nil when absent/retracted."
  [e a]
  (get (entity->map e) (attr->str (to-attr a))))

(defn all-entities
  "Set of integer entity ids present in the current state."
  []
  (set (for [d (current-rows) :when (not= (nth d 1) :db/ident)] (nth d 0))))

(defn eavt-query
  "Current datoms [e a v] matching {:entity e :attr a :value v} (all
  optional) via dao.space.query/match.  e may be an integer or a string
  entity name (unknown name matches nothing)."
  [{:keys [entity attr value]}]
  (when (or (nil? entity) (some? (eid-of entity)))
    (let [pat [(if (some? entity) (eid-of entity) '_)
               (if (some? attr) (to-attr attr) '_)
               (if (some? value) (to-val value) '_)]
          res (q/match (view) pat)]
      (mapv (fn [r] [(nth r 0) (attr->str (nth r 1)) (from-val (nth r 2))]) res))))

(defn scan
  "Current datoms [e a v] where entity matches prefix (nil = all; a numeric
  prefix matches the integer id's string form, otherwise the entity NAME
  must start with prefix) and attr equals attr (nil = all).  The e slot is
  the entity's :entity/name when it has one, else the integer id."
  [prefix attr]
  (let [a0 (when attr (to-attr attr))
        p (when (seq (str prefix)) (str prefix))
        numeric-p (when p (boolean (re-matches #"[0-9]+" p)))
        names (name->eid)]
    (vec (for [d (current-rows)
               :let [e (nth d 0) a (nth d 1)]
               :when (and (not= a :db/ident)
                          (or (or (nil? p) (and numeric-p (str/starts-with? (str e) p)))
                              (when-let [nm (name-of e)] (str/starts-with? nm p)))
                          (or (nil? a0) (= a0 a)))]
           [(or (some (fn [[nm id]] (when (= id e) nm)) names) e)
            (attr->str a) (from-val (nth d 2))]))))

(defn query
  "Datalog via dao.space.query.datomic/q against the current-state db:
  (query '[:find ?e ?n :where [?e :shop/name ?n]]) -> [[16 \"Pho\"] ...]."
  [qform & args]
  (apply dq/q qform (view) args))

(defn pull
  "Projection via dao.space.query/match over the current view, or a single
  entity map through entity->map when pattern is nil."
  ([e] (entity->map e))
  ([e pattern] (q/match (view) pattern)))

(defn fold
  "Fold d5 datoms [e a v t m] into {e {:attr value}} via dao.space's current
  interpreter (greatest t per [e a v], retractions removed)."
  [datoms]
  (let [cur (q/rows (q/current (q/relation (vec datoms))))]
    (reduce (fn [m [e a v]] (assoc m e (assoc (get m e {}) a v))) {} cur)))

(defn d5-doc
  "datom.world/d5 document for entity id e: current-state datoms
  [[e \"attr\" v t m] ...] with \"head\" sha256 over that vector."
  [e]
  (let [eid (or (eid-of e) (throw (ex-info "unknown entity" {:entity e})))
        ds (vec (for [d (filter (fn [d] (= eid (nth d 0))) (:datoms (st)))]
                  [(nth d 0) (attr->str (nth d 1)) (from-val (nth d 2))
                   (long (nth d 3)) (nth d 4)]))]
    {"protocol" d5-protocol "version" 1 "entity" eid
     "head" (head-str ds) "count" (count ds) "datoms" ds}))
