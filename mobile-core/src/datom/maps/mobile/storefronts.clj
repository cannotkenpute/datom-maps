(ns datom.maps.mobile.storefronts
  "Local-first storefront onboarding: drafts and published storefront records.

  A storefront is a small datom.world/d5 document (entity `shop:<slug>`) that
  says what the shop is, which template renders it, how it is branded, where
  it is attached (standalone, or attached to a place on datom.maps), and how
  it takes payment (merchant Algorand address; accepted assets ALGO (0) and
  USDC (ASA 31566704), 6 decimals).

  Everything is written to DATOM_STORAGE_DIR/storefronts/<slug>.edn on this
  node only — nothing is published until the user chooses to; publishing just
  marks the record `status: published` and returns its d5 document. The
  storefront page is rendered server-side from the record
  (GET /shop/<slug>/) so the onboarding preview is the real template.

  Routes (see http_server.clj):
    GET  /api/storefront/draft?slug=..   -> draft JSON (or null)
    POST /api/storefront/draft           -> save draft (JSON body)
    POST /api/storefront/publish         -> publish a draft (JSON body {slug})
    GET  /api/storefronts                -> local storefronts list (JSON)
    GET  /api/storefront/<slug>          -> record (draft or published) JSON
    GET  /shop/<slug>/                   -> storefront HTML (template)
    GET  /shop/<slug>/?preview=1         -> preview HTML for the onboarding iframe (reads draft)"
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.security MessageDigest]))

(def usdc-asset-id 31566704)
(def assets [{:asset 0 :symbol "ALGO" :decimals 6}
             {:asset usdc-asset-id :symbol "USDC" :decimals 6}])
(def valid-assets #{0 usdc-asset-id})
(def templates #{"counter" "menu-board" "shelf" "makers" "events-tickets"})
(def template-info
  [{:id "counter" :name "Counter" :desc "Restaurant & mobile ordering: menu grid, cart, checkout, order tracking."}
   {:id "menu-board" :name "Menu Board" :desc "Café, bakery: a menu with info, minimal cart."}
   {:id "shelf" :name "Shelf" :desc "General retail: product grid with categories."}
   {:id "makers" :name "Makers" :desc "Few items, story-forward."}
   {:id "events-tickets" :name "Events / Tickets" :desc "Dated items with capacity."}])
(def d5-meta {"protocol" "datom.world/d5" "datom/maps" "storefront/v1"})

(defonce store (atom nil)) ;; {:storage-dir "..."}

(defn valid-address? [s]
  (and (string? s) (boolean (re-matches #"[A-Z2-7]{58}" (str/trim s)))))

(defn valid-slug? [s]
  (and (string? s) (boolean (re-matches #"[a-z0-9][a-z0-9-]{0,39}" s))))

(defn now-tx [] (quot (System/currentTimeMillis) 1000))

(defn sha256-head [s]
  (let [md (MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes ^String s "UTF-8"))]
    (str "sha256-" (apply str (map #(format "%02x" (bit-and % 0xff)) bs)))))

;; ---------------------------------------------------------------------------
;; storage
;; ---------------------------------------------------------------------------

(defn init! [storage-dir]
  (let [dir (io/file storage-dir "storefronts")]
    (.mkdirs dir)
    (reset! store {:storage-dir storage-dir})
    (count (filter #(str/ends-with? (.getName ^java.io.File %) ".edn") (.listFiles dir)))))

(defn- dir [] (when-let [sd (:storage-dir @store)] (io/file sd "storefronts")))

(defn- rec-file [storage-dir slug] (io/file (io/file storage-dir "storefronts") (str slug ".edn")))

(defn- read-rec [storage-dir slug]
  (when (and (valid-slug? slug) storage-dir)
    (let [f (rec-file storage-dir slug)]
      (when (.exists f)
        (try (edn/read-string (slurp f :encoding "UTF-8")) (catch Exception _ nil))))))

(defn- write-rec! [rec]
  (let [sd (:storage-dir @store)
        f (rec-file sd (:slug rec))
        tmp (io/file (str (.getPath f) ".tmp"))]
    (.mkdirs (.getParentFile f))
    (spit tmp (pr-str rec) :encoding "UTF-8")
    (.renameTo tmp f)
    rec))

(defn all-recs
  "All storefront records on this node, newest updated first."
  []
  (let [d (dir)]
    (if (and d (.isDirectory d))
      (->> (.listFiles d)
           (filter #(str/ends-with? (.getName ^java.io.File %) ".edn"))
           (filter #(not (str/ends-with? (.getName ^java.io.File %) ".orders.edn")))
           (keep (fn [^java.io.File f]
                   (try (edn/read-string (slurp f :encoding "UTF-8")) (catch Exception _ nil))))
           (filter #(and (map? %) (:slug %)))
           (sort-by :updated_at >)
           vec)
      [])))

;; ---------------------------------------------------------------------------
;; normalization / validation
;; ---------------------------------------------------------------------------

(defn- clamp-str [s n] (let [s (str (or s ""))] (subs s 0 (min n (count s)))))

(defn- slugify [s]
  (-> (str/lower-case (str (or s "")))
      (str/replace #"[^a-z0-9]+" "-")
      (str/replace #"^-+|-+$" "")
      (subs 0 (min 40 (count (str/lower-case (str (or s ""))))))))

(defn- norm-bool [v] (boolean (and v (not (contains? #{"false" "0" false ""} v)))))

(defn normalize-draft
  "Coerce an arbitrary JSON map into a storefront draft. Returns the draft map.
  Throws ex-info {:errors {..}} when required fields are invalid on publish."
  [body]
  (let [name (str/trim (str (or (:name body) "")))
        slug0 (str/trim (str (or (:slug body) "")))
        slug (if (valid-slug? slug0) slug0 (slugify (if (seq name) name slug0)))
        attach (:attachment body)
        ak (if (map? attach) (str (:kind attach)) "standalone")
        attachment (if (= ak "place")
                     {:kind "place"
                      :place_id (clamp-str (or (:place_id attach) (:placeId attach)) 160)
                      :place_name (clamp-str (or (:place_name attach) (:placeName attach)) 120)}
                     {:kind "standalone"})
        tpl (str (or (:template body) "counter"))
        template (if (contains? templates tpl) tpl "counter")
        br (if (map? (:branding body)) (:branding body) {})
        branding {:accent (if (re-matches #"#[0-9a-fA-F]{3,8}" (str (:accent br)))
                            (str (:accent br)) "#0a5cd1")
                  :bg (if (contains? #{"light" "dark"} (str (:bg br))) (str (:bg br)) "light")
                  :align (if (= "center" (str (:align br))) "center" "left")
                  :logo (when (string? (:logo br)) (when (<= (count (:logo br)) 300000) (:logo br)))
                  :cover (when (string? (:cover br)) (when (<= (count (:cover br)) 900000) (:cover br)))}
        pay (if (map? (:payments body)) (:payments body) {})
        merchant (str/trim (str (or (:merchant pay) "")))
        aset (let [a (or (:assets pay) [0 usdc-asset-id])]
               (if (and (sequential? a) (seq a))
                 (vec (distinct (filter valid-assets (map #(long %) a))))
                 [0 usdc-asset-id]))
        payments {:merchant merchant
                  :assets aset
                  :network (if (= "testnet" (str (:network pay))) "testnet" "mainnet")}
        status (if (= "published" (str (:status body))) "published" "draft")
        tx (now-tx)]
    {:slug slug
     :name (clamp-str name 80)
     :blurb (clamp-str (or (:blurb body) "") 120)
     :attachment attachment
     :template template
     :branding branding
     :payments payments
     :status status
     :updated_at tx}))

(defn- field-errors [rec]
  (let [{:keys [slug name payments]} rec
        errs (cond-> {}
               (not (valid-slug? (str slug))) (assoc "slug" "Slug: lowercase letters, digits, dashes (max 40)")
               (str/blank? (str name)) (assoc "name" "Name is required")
               (not (valid-address? (str (:merchant payments)))) (assoc "payments.merchant" "A 58-character Algorand address is required")
               (empty? (:assets payments)) (assoc "payments.assets" "Pick at least one of ALGO / USDC"))]
    errs))

;; ---------------------------------------------------------------------------
;; public operations
;; ---------------------------------------------------------------------------

(defn get-record [slug]
  (when-let [sd (:storage-dir @store)] (read-rec sd slug)))

(defn save-draft! [body]
  (let [base (let [slug (str/trim (str (or (:slug body) (slugify (str (or (:name body) ""))))))]
               (when (seq slug) (get-record slug)))
        rec (merge (normalize-draft body)
                   {:created_at (or (:created_at base) (now-tx))
                    :updated_at (now-tx)
                    :status (if (= "published" (:status base)) "published" "draft")})]
    (when-not (valid-slug? (:slug rec))
      (throw (ex-info "Storefront needs a name or slug" {:status 422 :field "slug"})))
    (write-rec! rec)))

(defn publish! [slug]
  (let [rec (get-record slug)]
    (when-not rec (throw (ex-info "unknown storefront" {:status 404 :field "slug"})))
    (let [errs (field-errors rec)]
      (when (seq errs) (throw (ex-info "storefront is not ready to publish" {:status 422 :errors errs})))
      (write-rec! (assoc rec :status "published" :published_at (or (:published_at rec) (now-tx)) :updated_at (now-tx))))))

(defn d5-doc
  "The storefront as a datom.world/d5 document (entity shop:<slug>)."
  [rec]
  (let [tx (or (:updated_at rec) 0)
        e (str "shop:" (:slug rec))
        v (fn [attr val] (when (some? val) [e attr val tx d5-meta]))
        pay (:payments rec)
        br (:branding rec)
        att (:attachment rec)
        datoms (vec (remove nil?
                            [(v "shop/name" (:name rec))
                             (v "shop/blurb" (:blurb rec))
                             (v "shop/template" (:template rec))
                             (v "shop/pay" {:merchant (:merchant pay) :assets (:assets pay) :network (:network pay)})
                             (v "shop/branding" {:accent (:accent br) :bg (:bg br) :align (:align br)})
                             (v "shop/attachment" (if (= "place" (:kind att))
                                                    {:kind "place" :place (str "place:" (:place_id att)) :place_name (:place_name att)}
                                                    {:kind "standalone"}))
                             (when (:logo br) (v "shop/logo" (:logo br)))
                             (when (:cover br) (v "shop/cover" (:cover br)))
                             (v "shop/status" (:status rec))]))]
    {"protocol" "datom.world/d5" "version" 1 "entity" e
     "head" (sha256-head (pr-str (vec datoms)))
     "count" (count datoms)
     "datoms" datoms}))

(defn list-json [wallet]
  (let [recs (all-recs)
        recs (if (and wallet (not (str/blank? wallet)))
               (filter #(= (str/trim (str wallet)) (get-in % [:payments :merchant])) recs)
               recs)]
    (json/write-str
      {:protocol "datom.world/d5" :entity "catalog:storefronts"
       :count (count recs)
       :storefronts (vec (for [r recs]
                           (select-keys r [:slug :name :blurb :template :status :attachment
                                           :branding :payments :updated_at :created_at :published_at])))})))

;; ---------------------------------------------------------------------------
;; key / number coercion helpers (JSON bodies may carry keyword or string keys)
;; ---------------------------------------------------------------------------

(defn- kw
  "The keyword for v (keyword or string); nil when v is nil or blank."
  [v]
  (cond (keyword? v) v
        (string? v) (when-not (str/blank? v) (keyword v))
        :else nil))

(defn- as-long
  "Coerce a JSON number (or numeric string) to a long; nil when absent/blank.
  Throws for non-integer numbers (e.g. 1.5)."
  [v]
  (cond (nil? v) nil
        (integer? v) (long v)
        (number? v) (let [l (long v)]
                      (if (== (double v) (double l)) l
                          (throw (ex-info "not an integer" {:value v}))))
        (string? v) (when-not (str/blank? v)
                      (let [s (str/trim v)]
                        (try (let [d (bigdec s)] (.longValueExact d))
                             (catch Exception _ (throw (ex-info "not an integer" {:value v}))))))
        :else (throw (ex-info "not a number" {:value v}))))

(defn- bytes-seq [s] (map #(bit-and (int %) 0xff) (str s)))

(defn- sha256-bytes [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (str "sha256-" (apply str (map #(format "%02x" %) (.digest md bs))))))

;; ---------------------------------------------------------------------------
;; items
;; ---------------------------------------------------------------------------

(def item-id-re #"[a-zA-Z0-9_-]{1,48}")
(def max-items 200)

(defn- num-key-fetch [m k]
  (when (map? m) (let [v (get m k)]
                   (if (nil? v) (get m (name k)) v))))

(defn- item-errors [slug items]
  (let [errs (atom (cond-> {}
                     (not (vector? items)) (assoc "items" "items must be a list")
                     (> (count items) max-items) (assoc "items" (str "at most " max-items " items"))))
        seen (volatile! #{})
        entries (if (vector? items) (map-indexed vector items) [])]
    (doseq [[idx it] entries]
      (let [p (str "items." idx ".")
            it (if (map? it) it {})
            provided (num-key-fetch it :id)
            id-str (when (some? provided) (str provided))
            explicit? (not (str/blank? id-str))
            gen-id (str slug "-i" idx)]
        (when explicit?
          (let [clean? (boolean (re-matches item-id-re id-str))
                dup? (and clean? (contains? @seen id-str))
                use-id (if (and clean? (not dup?)) id-str gen-id)]
            ;; invalid-format ids are replaced by a generated id (not an error);
            ;; a duplicate of a clean id is an error
            (when dup? (swap! errs assoc (str p "id") "duplicate item id"))
            (vswap! seen conj use-id)))
        (let [nm (num-key-fetch it :name)
              desc (num-key-fetch it :desc)
              grp (num-key-fetch it :group)]
          (when (or (not (string? nm)) (str/blank? (str/trim nm)))
            (swap! errs assoc (str p "name") "Name is required"))
          (when (and (string? nm) (> (count (str/trim nm)) 80))
            (swap! errs assoc (str p "name") "Name must be 80 characters or fewer"))
          (when (and (some? grp) (> (count (str grp)) 40))
            (swap! errs assoc (str p "group") "Group must be 40 characters or fewer"))
          (when (and (some? desc) (> (count (str desc)) 200))
            (swap! errs assoc (str p "desc") "Description must be 200 characters or fewer")))
        (let [pa0 (or (num-key-fetch it :price_algo) (num-key-fetch it :price_algo_micro))
              pu0 (or (num-key-fetch it :price_usdc) (num-key-fetch it :price_usdc_micro))
              ok? (fn [v] (and (integer? v) (not (neg? v))))
              pa (try (or (as-long pa0) 0) (catch Exception _ ::bad))
              pu (try (or (as-long pu0) 0) (catch Exception _ ::bad))
              bad (fn [v] (or (= ::bad v) (not (ok? v))))]
          (when (bad pa) (swap! errs assoc (str p "price_algo") "Price must be a non-negative integer (micro units)"))
          (when (bad pu) (swap! errs assoc (str p "price_usdc") "Price must be a non-negative integer (micro units)"))
          (when (and (ok? pa) (ok? pu) (= 0 pa) (= 0 pu))
            (swap! errs assoc (str p "price_algo") "at least one price must be greater than 0")))))
    @errs))

(defn- norm-item [slug idx it]
  (let [id-str (some-> (num-key-fetch it :id) str)
        id (if (and id-str (not (str/blank? id-str)) (re-matches item-id-re id-str))
             id-str
             (str slug "-i" idx))
        nm (str/trim (str (or (num-key-fetch it :name) "")))
        grp (num-key-fetch it :group)
        desc (num-key-fetch it :desc)
        pa (or (num-key-fetch it :price_algo) (num-key-fetch it :price_algo_micro))
        pu (or (num-key-fetch it :price_usdc) (num-key-fetch it :price_usdc_micro))]
    {:id id
     :name nm
     :group (if (str/blank? (str grp)) "Menu" (clamp-str grp 40))
     :desc (clamp-str (or desc "") 200)
     :price_algo (long (or (as-long pa) 0))
     :price_usdc (long (or (as-long pu) 0))}))

(defn set-items!
  "Replace a storefront's :items vector. `items` is a vector of maps with
  :id (optional; generated `<slug>-i<idx>` when missing/invalid), :name
  (required, 1-80 chars), :group (default \"Menu\"), :desc (<=200),
  :price_algo / :price_usdc (non-negative integer micro units; also
  :price_algo_micro / :price_usdc_micro). At least one price > 0 per item,
  max 200 items. Persists the record and returns it."
  [slug items]
  (let [rec (get-record slug)]
    (when-not rec (throw (ex-info "unknown storefront" {:status 404 :field "slug"})))
    (let [items' (if (vector? items) items (vec items))
          errs (item-errors slug items')]
      (when (seq errs) (throw (ex-info "invalid items" {:status 422 :errors errs})))
      (let [normed (vec (map-indexed #(norm-item slug %1 %2) items'))
            tx (max (now-tx) (inc (long (or (:tx rec) 0))))
            rec' (assoc rec :items normed :tx tx :updated_at tx)]
        (write-rec! rec')
        rec'))))

;; ---------------------------------------------------------------------------
;; partial record update
;; ---------------------------------------------------------------------------

(defn update-record!
  "Merge partial fields from `body` into an existing storefront record:
  :name :blurb :template :branding :payments :attachment (and :slug). Coerces
  and validates like normalize-draft. Keeps :status, :created_at,
  :published_at and :items intact. Bumps :tx and :updated_at. Throws
  ex-info {:status 404} for an unknown slug, {:status 422 :errors ..} when
  the merged record is invalid. Returns the updated record."
  [slug body]
  (let [base (get-record slug)]
    (when-not base (throw (ex-info "unknown storefront" {:status 404 :field "slug"})))
    (let [body (into {} (for [[k v] (or body {})] [(kw k) v]))
          slug' (some-> (:slug body) str str/trim)
          merged (-> base
                     (merge body)
                     (assoc :slug (if (and slug' (valid-slug? slug'))
                                    slug'
                                    (:slug base)))) ;; slug is immutable via this op
          d (normalize-draft merged)
          tx (max (now-tx) (inc (long (or (:tx base) 0))))
          next-status (cond (= "published" (:status base)) "published"
                            (nil? (:status body)) "draft"
                            :else (:status d))
          rec' (-> (merge base d)
                   (assoc :slug (:slug base)
                          :status next-status
                          :created_at (or (:created_at base) tx)
                          :published_at (:published_at base)
                          :items (vec (:items base))
                          :tx tx
                          :updated_at tx))
          fe (field-errors rec')]
      (when (seq fe)
        (throw (ex-info "invalid storefront" {:status 422 :errors fe})))
      (write-rec! rec')
      rec')))

;; ---------------------------------------------------------------------------
;; orders (append-only d5 datoms: storefronts/<slug>.orders.edn)
;; ---------------------------------------------------------------------------

(def order-id-re #"[a-zA-Z0-9_-]{6,48}")
(def txid-re #"[A-Z2-7]{52}")
(def order-statuses ["cart" "paying" "paid" "preparing" "ready" "done" "cancelled"])
(def order-transitions
  {"cart"      #{"paying" "paid" "cancelled"}
   "paying"    #{"paid" "cancelled"}
   "paid"      #{"preparing" "cancelled"}
   "preparing" #{"ready" "cancelled"}
   "ready"     #{"done"}
   "done"      #{}
   "cancelled" #{}})

(defn- orders-file [storage-dir slug]
  (io/file (io/file storage-dir "storefronts") (str slug ".orders.edn")))

(defn- read-orders* [storage-dir slug]
  (if (and (valid-slug? slug) storage-dir)
    (let [f (orders-file storage-dir slug)]
      (if (.exists f)
        (try (let [v (edn/read-string (slurp f :encoding "UTF-8"))]
               (if (vector? v) v []))
             (catch Exception _ []))
        []))
    []))

(defn- write-orders*! [storage-dir slug datoms]
  (let [f (orders-file storage-dir slug)
        tmp (io/file (str (.getPath f) ".tmp"))]
    (.mkdirs (.getParentFile f))
    (spit tmp (pr-str (vec datoms)) :encoding "UTF-8")
    (.renameTo tmp f)
    (vec datoms)))

(defn- order-datoms* [storage-dir slug] (read-orders* storage-dir slug))

(defn fold-order-datoms
  "Fold order datom vectors [entity attr value tx meta] into a vector of order
  maps keyed by the attribute strings (\"order/id\", \"order/status\", ...).
  Each map carries \"order/entity\" and \"order/items\" = [[item-id qty]..] and
  \"order/item_lines\" = {item-id qty}. When the same attr appears on an entity
  more than once, the LAST one (highest tx, then latest position) wins."
  [datoms]
  (let [txv (fn [tx] (if (number? tx) (long tx) 0))
        datoms' (map-indexed vector (filter #(and (sequential? %) (>= (count %) 5)) datoms))
        by-e (reduce (fn [m [i d]]
                       (let [[e attr v tx] d]
                         (update m e (fnil conj []) [txv tx i attr v])))
                     (array-map) datoms')]
    (mapv (fn [[e ds]]
            (let [ds (sort-by (fn [[tx i _ _]] [tx i]) ds)
                  attrs (reduce (fn [m [_ _ _ attr v]] (assoc m (name attr) v)) {} ds)
                  raw-items (get attrs "order/items")
                  lines (cond
                          (and (sequential? raw-items) (every? sequential? raw-items)
                               (every? #(= 2 (count %)) raw-items))
                          (reduce (fn [m [iid qty]] (assoc m iid qty)) {} raw-items)
                          :else (reduce (fn [m [_ _ _ attr v]]
                                          (if (and (= "order/item_lines" (name attr))
                                                   (sequential? v) (>= (count v) 2))
                                            (assoc m (first v) (second v))
                                            m))
                                        {} ds))]
              (assoc attrs "order/entity" e "order/item_lines" lines)))
          by-e)))

(defn orders-doc
  "The shop's orders as a datom.world/d5 document (entity shop:<slug>/orders)."
  [slug]
  (let [datoms (let [sd (:storage-dir @store)] (if sd (order-datoms* sd slug) []))]
    {"protocol" "datom.world/d5"
     "version" 1
     "entity" (str "shop:" slug "/orders")
     "head" (sha256-head (pr-str datoms))
     "count" (count datoms)
     "datoms" datoms
     "orders" (fold-order-datoms datoms)}))

(defn- find-order [folded oid]
  (first (filter #(= oid (get % "order/id")) folded)))

(defn append-order!
  "Append a new order (status \"cart\") as d5 datoms in one tx. `body` takes
  keyword or string keys: :id (#\"[a-zA-Z0-9_-]{6,48}\"), :items vector of
  [itemId qty] (qty 1..999, itemId must exist in the store's :items),
  :asset (0 or 31566704), optional :buyer (Algorand address), :note (<=200).
  Total is computed from the shop's item prices for the chosen asset; a line
  whose item has no price in that asset is rejected. Idempotent on :id.
  Returns {:order folded-map :doc orders-doc :duplicate? boolean}."
  [slug body]
  (let [shop (get-record slug)]
    (when-not shop (throw (ex-info "unknown storefront" {:status 404 :field "slug"})))
    (let [body (into {} (for [[k v] (or body {})] [(kw k) v]))
          oid (some-> (:id body) str)
          oid (if (and oid (re-matches order-id-re oid)) oid (str oid))
          existing (find-order (fold-order-datoms (order-datoms* (:storage-dir @store) slug)) oid)]
      ;; Idempotency is checked first so retries with the same id are harmless.
      (if (and oid (re-matches order-id-re oid) existing)
        {:order existing :doc (orders-doc slug) :duplicate? true}
        (do
          (when-not (re-matches order-id-re (str oid))
            (throw (ex-info "invalid order id" {:status 422 :errors {"id" "Order id: 6-48 letters, digits, - and _"}})))
          (let [asset0 (:asset body)
                asset (try (as-long asset0) (catch Exception _ nil))
                items0 (:items body)
                items (if (sequential? items0) (vec items0) items0)
                buyer0 (:buyer body)
                buyer (when (some? buyer0) (str/trim (str buyer0)))
                note0 (:note body)
                note (if (nil? note0) "" (clamp-str note0 200))
                errs (cond-> {}
                       (not (contains? valid-assets (or asset -1)))
                       (assoc "asset" "Pick a supported asset (ALGO 0 or USDC 31566704)")
                       (not (and (vector? items) (seq items)))
                       (assoc "items" "Order needs at least one item")
                       (and (some? buyer0) (not (str/blank? buyer)) (not (valid-address? buyer)))
                       (assoc "buyer" "Buyer must be a 58-character Algorand address")
                       (and (some? note0) (> (count (str note0)) 200))
                       (assoc "note" "Note must be 200 characters or fewer"))
                by-id (into {} (map (juxt :id identity) (:items shop)))
                price-key (if (= 0 asset) :price_algo :price_usdc)
                [lines lines-errs]
                (if (and (vector? items) (seq items) (not (contains? errs "asset")))
                  (reduce (fn [[acc lerrs] [idx it]]
                            (let [iid0 (if (map? it) (or (:id it) (get it "id"))
                                           (when (sequential? it) (nth it 0 nil)))
                                  q0 (if (map? it) (or (:qty it) (get it "qty"))
                                         (when (sequential? it) (nth it 1 nil)))
                                  iid (some-> iid0 str)
                                  qty (try (as-long q0) (catch Exception _ nil))
                                  shop-item (get by-id iid)
                                  price (get shop-item price-key)]
                              (cond
                                (not shop-item)
                                [acc (assoc lerrs (str "items." idx) (str "unknown item: " iid))]
                                (not (and qty (<= 1 qty 999)))
                                [acc (assoc lerrs (str "items." idx ".qty") "Quantity must be between 1 and 999")]
                                (or (nil? price) (zero? (long price)))
                                [acc (assoc lerrs (str "items." idx) "item has no price in the selected asset")]
                                :else [(conj acc [iid qty]) lerrs])))
                          [[] {}] (map-indexed vector items))
                  [[] {}])
                errs (merge errs lines-errs)
                errs (if (seq lines-errs)
                       (assoc errs "items" (str/join "; " (map (fn [[k v]] (str k " " v)) lines-errs)))
                       errs)
                total (long (reduce (fn [t [iid qty]]
                                      (+ t (* (long qty) (long (get (get by-id iid) price-key 0)))))
                                    0 lines))
                errs (if (and (empty? errs) (seq lines) (<= total 0))
                       (assoc errs "total" "Order total must be greater than zero")
                       errs)]
            (when (seq errs)
              (throw (ex-info "invalid order" {:status 422 :errors errs})))
            (let [tx (now-tx)
                  e (str "shop:" slug "/order:" oid)
                  pay-to (get-in shop [:payments :merchant])
                  ds (cond-> [[e "order/id" oid tx d5-meta]
                              [e "order/shop" (str "shop:" slug) tx d5-meta]
                              [e "order/items" lines tx d5-meta]
                              [e "order/item_lines" lines tx d5-meta]
                              [e "order/total" total tx d5-meta]
                              [e "order/pay_asset" asset tx d5-meta]
                              [e "order/pay_to" pay-to tx d5-meta]
                              [e "order/status" "cart" tx d5-meta]
                              [e "order/created_at" tx tx d5-meta]]
                       (and buyer (not (str/blank? buyer))) (conj [e "order/buyer" buyer tx d5-meta])
                       (seq note) (conj [e "order/note" note tx d5-meta]))
                  all (into (order-datoms* (:storage-dir @store) slug) ds)]
              (write-orders*! (:storage-dir @store) slug all)
              (let [doc (orders-doc slug)
                    order (find-order (fold-order-datoms all) oid)]
                {:order order :doc doc}))))))))

(defn transition-order!
  "Append a status transition for order `oid` of shop `slug`. Allowed
  transitions: cart->paying|paid|cancelled, paying->paid|cancelled,
  paid->preparing|cancelled, preparing->ready|cancelled, ready->done.
  `body` takes :status and optional :tx_id (required, 52 chars [A-Z2-7], for
  paying/paid) and :buyer. Appends [e \"order/status\" to tx] plus (for
  paying/paid) [e \"order/tx_id\" txid tx]. Throws 404 unknown shop/order,
  409 {:field \"status\"} on an illegal transition, 422 on bad input.
  Returns {:order folded-map :doc orders-doc}."
  [slug oid body]
  (let [shop (get-record slug)]
    (when-not shop (throw (ex-info "unknown storefront" {:status 404 :field "slug"})))
    (let [body (into {} (for [[k v] (or body {})] [(kw k) v]))
          sd (:storage-dir @store)
          datoms (order-datoms* sd slug)
          folded (fold-order-datoms datoms)
          existing (find-order folded (str oid))
          to (some-> (:status body) str str/trim)]
      (when-not existing (throw (ex-info "unknown order" {:status 404 :field "order"})))
      (when-not (contains? (set order-statuses) to)
        (throw (ex-info "unknown order status" {:status 422 :field "status"
                                                :errors {"status" (str "status must be one of " (str/join ", " order-statuses))}})))
      (let [from (str (get existing "order/status"))
            allowed (get order-transitions from #{})]
        (when-not (contains? allowed to)
          (throw (ex-info "illegal order transition" {:status 409 :field "status"
                                                      :from from :to to})))
        (let [txid0 (or (:tx_id body) (:txId body) (:txid body))
              txid (some-> txid0 str str/trim)
              needs-tx? (#{"paying" "paid"} to)]
          (when (and needs-tx? (not (and txid (re-matches txid-re txid))))
            (throw (ex-info "tx_id required for status paying/paid"
                            {:status 422 :errors {"tx_id" "tx_id required for status paying/paid"}})))
          (let [buyer0 (:buyer body)
                buyer (some-> buyer0 str str/trim)
                tx (max (now-tx) (inc (long (or (get existing "order/created_at") 0))))
                e (str "shop:" slug "/order:" oid)
                ds (cond-> [[e "order/status" to tx d5-meta]]
                     (and needs-tx? txid) (conj [e "order/tx_id" txid tx d5-meta])
                     (and buyer (not (str/blank? buyer))) (conj [e "order/buyer" buyer tx d5-meta]))
                all (into datoms ds)]
            (write-orders*! sd slug all)
            {:order (find-order (fold-order-datoms all) (str oid))
             :doc (orders-doc slug)}))))))

(defn list-orders-json [slug] (json/write-str (orders-doc slug)))

;; ---------------------------------------------------------------------------
;; unpublish / delete
;; ---------------------------------------------------------------------------

(defn unpublish!
  "Move a storefront back to draft. Keeps :published_at. Returns the record."
  [slug]
  (let [rec (get-record slug)]
    (when-not rec (throw (ex-info "unknown storefront" {:status 404 :field "slug"})))
    (let [tx (max (now-tx) (inc (long (or (:tx rec) 0))))
          rec' (assoc rec :status "draft" :tx tx :updated_at tx)]
      (write-rec! rec')
      rec')))

(defn delete-store!
  "Delete the record file and the orders file for `slug`. Returns true when
  anything was removed, false otherwise."
  [slug]
  (let [sd (:storage-dir @store)
        r (when (and sd (valid-slug? slug)) (rec-file sd slug))
        o (when (and sd (valid-slug? slug)) (orders-file sd slug))
        d1 (boolean (and r (.exists r) (.delete r)))
        d2 (boolean (and o (.exists o) (.delete o)))]
    (or d1 d2)))

;; ---------------------------------------------------------------------------
;; storefront HTML (server-rendered from the record; the same page the
;; onboarding preview iframe shows)
;; ---------------------------------------------------------------------------

(defn- esc [s]
  (-> (str (or s ""))
      (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;") (str/replace "'" "&#39;")))

(defn- money-micro [n] (let [n (long (or n 0))] (format "%.2f" (/ n 1000000.0))))

(defn- sample-items [rec]
  (let [t (:template rec)
        base {"counter" [["Bún bò Huế" "Rich lemongrass beef noodle soup" 14000000 12000000]
                         ["Phở gà" "Poached chicken, clear broth, herbs" 12000000 11000000]
                         ["Bánh mì thịt nướng" "Grilled pork baguette" 6500000 5500000]
                         ["Trà đá" "Iced green tea" 1500000 1000000]]
              "menu-board" [["Croissant" "Butter croissant" 3500000 3000000]
                            ["Flat white" "Double shot, steamed milk" 4500000 4000000]
                            ["Sourdough loaf" "Country loaf" 8000000 7000000]]
              "shelf" [["Notebook" "A5 dot grid" 9000000 8000000]
                       ["Fountain pen" "Medium nib" 25000000 22000000]
                       ["Ink bottle" "Blue black" 6000000 5000000]]
              "makers" [["Hand-thrown mug" "Stoneware, celadon glaze" 25000000 22000000]
                        ["Linen apron" "Natural" 35000000 32000000]]
              "events-tickets" [["Listening night" "Fri 20:00 · 30 seats" 20000000 18000000]
                                ["Pottery workshop" "Sat 10:00 · 8 seats" 45000000 40000000]]}
        items (get base t (get base "counter"))
        assets (vec (:assets (:payments rec)))
        show-usdc? (some #{usdc-asset-id} assets)
        show-algo? (some #{0} assets)]
    (for [[nm desc pa pu] items]
      {:name nm :desc desc
       :prices (cond-> []
                 show-algo? (conj {:symbol "ALGO" :amount (money-micro pa)})
                 show-usdc? (conj {:symbol "USDC" :amount (money-micro pu)}))})))

(defn template-body [rec]
  (let [br (:branding rec)
        tpl (:template rec)
        items (sample-items rec)
        pay (:payments rec)
        accent (or (:accent br) "#0a5cd1")
        dark? (= "dark" (:bg br))
        bg (if dark? "#12161b" "#ffffff")
        ink (if dark? "#eef2f6" "#151a20")
        muted (if dark? "#9aa7b4" "#5f6b78")
        border (if dark? "#26303a" "#e2e7ec")
        attach (:attachment rec)
        logo (:logo br)
        cover (:cover br)
        align (if (= "center" (:align br)) "center" "left")
        asset-line (str/join " · " (for [a (:assets pay)]
                                      (case (long a) 0 "ALGO" 31566704 "USDC" (str a))))
        tpl-css (case tpl
                  "menu-board" ".p-grid{grid-template-columns:1fr}"
                  "makers" ".p-grid{grid-template-columns:repeat(auto-fill,minmax(280px,1fr))}.p-item{min-height:180px}"
                  "events-tickets" ".p-grid{grid-template-columns:1fr}"
                  ".p-grid{grid-template-columns:repeat(auto-fill,minmax(220px,1fr))}")]
    (str
      "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
      "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
      "<title>" (esc (:name rec)) " — datom.maps storefront</title>"
      "<style>"
      "*{box-sizing:border-box}body{margin:0;font:15px/1.45 system-ui,-apple-system,\"Segoe UI\",Roboto,Arial,sans-serif;background:" bg ";color:" ink ";}"
      "a{color:" accent ";text-decoration:none}"
      ".wrap{max-width:960px;margin:0 auto;padding:0 20px 48px}"
      ".cover{height:220px;background:" border " center/cover no-repeat}"
      ".hdr{display:flex;align-items:flex-end;gap:14px;margin:" (if cover "-36px 0 0" "36px 0 0") ";text-align:" align "}"
      ".hdr.col{flex-direction:column;align-items:center}"
      ".logo{width:72px;height:72px;border-radius:16px;object-fit:cover;border:3px solid " bg ";background:" accent ";display:grid;place-items:center;color:#fff;font:700 28px system-ui;flex:none}"
      ".hdr h1{margin:0;font-size:30px;letter-spacing:-.4px}"
      ".blurb{color:" muted ";margin:6px 0 0;font-size:15px;max-width:560px}"
      ".meta{display:flex;gap:8px;flex-wrap:wrap;margin-top:10px}"
      ".pill{font:600 12px system-ui;padding:4px 10px;border-radius:999px;background:" (if dark? "#1d262f" "#f1f4f7") ";color:" ink ";}"
      ".pill.acc{background:" accent ";color:#fff}"
      ".p-grid{display:grid;gap:12px;margin-top:28px}"
      ".p-item{border:1px solid " border ";border-radius:14px;padding:16px;display:flex;flex-direction:column;gap:6px;background:" (if dark? "#161c22" "#fff") ";}"
      ".p-item h3{margin:0;font-size:16px}"
      ".p-item p{margin:0;color:" muted ";font-size:13.5px;flex:1}"
      ".p-price{display:flex;gap:10px;align-items:baseline;font-weight:700;color:" accent ";}"
      ".p-price small{font-weight:600;color:" muted ";font-size:12px}"
      ".p-add{margin-top:6px;border:0;border-radius:9px;padding:9px 12px;font:600 13px system-ui;color:#fff;background:" accent ";cursor:pointer}"
      ".foot{margin-top:36px;padding-top:16px;border-top:1px solid " border ";color:" muted ";font-size:12.5px;display:flex;flex-wrap:wrap;gap:8px 18px}"
      "</style></head><body>"
      (when cover (str "<div class=\"cover\" style=\"background-image:url('" (esc cover) "')\"></div>"))
      "<div class=\"wrap\"><div class=\"hdr" (if (= align "center") " col" "") "\">"
      (if logo
        (str "<img class=\"logo\" src=\"" (esc logo) "\" alt=\"\">")
        (str "<div class=\"logo\">" (esc (subs (str (:name rec) "S") 0 1)) "</div>"))
      "<div><h1>" (esc (:name rec)) "</h1>"
      (when (seq (:blurb rec)) (str "<p class=\"blurb\">" (esc (:blurb rec)) "</p>"))
      "<div class=\"meta\"><span class=\"pill acc\">" (esc (case tpl "counter" "Restaurant ordering" "menu-board" "Menu" "shelf" "Shop" "makers" "Makers" "events-tickets" "Events" tpl)) "</span>"
      (when (= "place" (:kind attach)) (str "<span class=\"pill\">@ " (esc (:place_name attach)) "</span>"))
      "<span class=\"pill\">" (esc asset-line) "</span>"
      "<span class=\"pill\">" (esc (:network pay)) "</span>"
      "</div></div></div>"
      "<div class=\"p-grid\">"
      (apply str
             (for [it items]
               (str "<div class=\"p-item\"><h3>" (esc (:name it)) "</h3><p>" (esc (:desc it)) "</p>"
                    "<div class=\"p-price\">" (apply str (for [p (:prices it)] (str p))) "</div>"
                    "<button class=\"p-add\" type=\"button\">Add</button></div>")))
      "</div>"
      "<div class=\"foot\"><span>Template: <b>" (esc tpl) "</b></span>"
      "<span>Merchant: <b>" (esc (:merchant pay)) "</b></span>"
      "<span>Served locally by datom.maps — dao.star / dao.commerce storefront</span>"
      "</div></div></body></html>")))
