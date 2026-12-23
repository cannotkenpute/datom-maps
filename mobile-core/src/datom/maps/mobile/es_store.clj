(ns datom.maps.mobile.es-store
  "EverShop data model translated to Clojure, persisted as datoms in the datom
  store HTTP API (datom.world/d5, served on DATOM_STORE_URL, default
  http://127.0.0.1:8789 — same store the EverShop node server uses).

  Entity layout (all attr names are the EverShop field names, camelCase kept
  out on purpose so the Clojure model reads like data):
    shop:<slug>                 shop/name shop/slug shop/owner shop/status
                                shop/branding shop/payments shop/blurb ...
    shop:<slug>/product:<uuid>  product/uuid product/name product/sku
                                product/price_algo product/price_usdc
                                product/description product/status (1|0)
                                product/inventory product/image_url
                                product/sku product/category product/shop
                                product/weight product/url_key
                                product/created_at product/updated_at
    shop:<slug>/category:<id>   category/id category/name category/shop
    cart:<uuid>                 cart/shop cart/items [{product qty name sku
                                price_algo price_usdc}] cart/updated_at
    order:<slug>/<id>           order/shop order/id order/status order/items
                                [[product-uuid qty] ...] order/total
                                order/pay_asset order/pay_to order/buyer
                                order/tx_id order/created_at order/updated_at

  Legacy fallback: shops that predate products keep their items in the
  `shop/items` vector ({id name group desc price_algo price_usdc}); the
  product functions surface those as products with id = item id when no
  product:* entity exists yet, so the new EverShop UI works for old shops."
  (:require [clojure.string :as str]
            [clojure.data.json :as json])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers
            HttpResponse$BodyHandlers]
           [java.time Duration]))

(def usdc-asset-id 31566704)
(def algo-asset-id 0)
(def asset-names {0 "ALGO" 31566704 "USDC" 3804567837 "ATLS"})

(defn store-url []
  (let [u (or (System/getenv "DATOM_STORE_URL") "http://127.0.0.1:8789")]
    (str/replace u #"/+$" "")))

(def ^:private client
  (delay (-> (HttpClient/newBuilder)
             (.connectTimeout (Duration/ofSeconds 4))
             (.build))))

(defn- http [method path body]
  (let [base (store-url)
        uri (URI/create (str base path))
        b (cond
            (= method :post) (-> (HttpRequest/newBuilder uri)
                                 (.timeout (Duration/ofSeconds 10))
                                 (.header "Content-Type" "application/json")
                                 (.POST (HttpRequest$BodyPublishers/ofString
                                         (json/write-str body) "UTF-8"))
                                 (.build))
            :else (-> (HttpRequest/newBuilder uri)
                      (.timeout (Duration/ofSeconds 10))
                      (.GET) (.build)))
        resp (.send ^HttpClient @client b (HttpResponse$BodyHandlers/ofString))
        status (.statusCode resp)
        text (.body resp)]
    {:status status
     :body (when (seq text) (try (json/read-str text) (catch Exception _ text)))}))

(defn- enc [s] (java.net.URLEncoder/encode (str s) "UTF-8"))

(defn get-entity
  "Entity map for a string entity name (e.g. \"shop:pho-lee-lf3d\"), or nil."
  [e]
  (let [{:keys [status body]} (http :get (str "/entity/" (enc e)) nil)]
    (if (and (= 200 status) (map? body)) body nil)))

(defn tx!
  "Transact datoms [[e a v] ...]. e may be a string entity name or an int id.
  Returns {:tx n :head .. :count k}."
  [datoms]
  (let [{:keys [status body]} (http :post "/tx" {"datoms" (vec datoms)})]
    (if (= 200 status)
      (let [b (if (string? body) (json/read-str body) body)]
        {:tx (get b "tx") :head (get b "head") :count (get b "count")})
      (throw (ex-info (str "datom tx failed: HTTP " status " " (pr-str body))
                      {:status status :body body})))))

(defn query
  "Datoms [[e a v tx meta] ...] filtered by prefix (entity name prefix, e.g.
  \"shop:x/product:\") and/or attr (e.g. \"shop/owner\")."
  ([] (query nil nil))
  ([prefix attr]
   (let [qs (str (when prefix (str "prefix=" (enc prefix)))
                 (when (and prefix attr) "&")
                 (when attr (str "attr=" (enc attr))))
         {:keys [status body]} (http :get (str "/query" (when (seq qs) (str "?" qs))) nil)]
     (if (= 200 status)
       (get body "datoms")
       []))))

(defn now-tx [] (quot (System/currentTimeMillis) 1000))

(defn rand-id []
  (let [alphabet "abcdefghijklmnopqrstuvwxyz0123456789"]
    (apply str (repeatedly 10 #(nth alphabet (rand-int (count alphabet)))))))

;; ---------------------------------------------------------------------------
;; shop (storefront)
;; ---------------------------------------------------------------------------

(defn shop-entity [slug] (str "shop:" slug))

(defn parse-jsonish [v]
  (cond
    (map? v) v
    (string? v) (try (json/read-str v :keywordize-keys false) (catch Exception _ v))
    :else v))

(defn shop
  "Storefront map for slug from the datom store: {:slug :name :blurb :owner
  :status :branding {:accent :bg :align} :payments {:merchant :assets
  :network} :template ...}. Keys as keywords. nil when absent."
  [slug]
  (when-let [ent (get-entity (shop-entity slug))]
    (let [branding (or (parse-jsonish (get ent "shop/branding")) {})
          pay (or (parse-jsonish (get ent "shop/payments")) {})
          owner (get ent "shop/owner" "")]
      {:slug (or (get ent "shop/slug") slug)
       :name (get ent "shop/name" slug)
       :blurb (get ent "shop/blurb" "")
       :template (get ent "shop/template" "counter")
       :owner owner
       :status (get ent "shop/status" "draft")
       :branding {:accent (get branding "accent" "#0a5cd1")
                  :bg (get branding "bg" "light")
                  :align (get branding "align" "left")}
       :payments {:merchant (get pay "merchant" owner)
                  :assets (vec (or (get pay "assets") [0 31566704]))
                  :network (get pay "network" "mainnet")}
       :created_at (get ent "shop/created_at")
       :updated_at (get ent "shop/updated_at")
       :published_at (get ent "shop/published_at")})))

(defn shops
  "All storefronts (simple scan over shop/owner attr; published only when
  published? true)."
  ([] (shops false))
  ([published?]
   (let [rows (query nil "shop/owner")
         slugs (distinct (map (fn [[e _ _]] (str/replace (str e) #"^shop:" "")) rows))
         recs (keep shop slugs)]
     (if published?
       (filter #(= "published" (:status %)) recs)
       recs))))

;; ---------------------------------------------------------------------------
;; products (EverShop product model)
;; ---------------------------------------------------------------------------

(defn product-entity [slug puuid] (str "shop:" slug "/product:" puuid))

(defn- legacy-items [slug]
  (get-entity (shop-entity slug)))

(defn legacy-products
  "Fallback when a shop has no product:* entities: its shop/items vector."
  [slug]
  (let [ent (legacy-items slug)
        items (parse-jsonish (get ent "shop/items"))]
    (when (sequential? items)
      (vec (for [it items
                 :when (map? it)]
             {:id (get it "id")
              :uuid (get it "id")
              :name (get it "name" "")
              :sku (str/upper-case (get it "id" ""))
              :description (get it "desc" "")
              :category (get it "group" "Menu")
              :price_algo (get it "price_algo" 0)
              :price_usdc (get it "price_usdc" 0)
              :status 1
              :inventory 99
              :legacy? true})))))

(defn- product-from-entity [ent]
  (let [e (or (parse-jsonish ent) {})]
    {:id (get e "product/uuid")
     :uuid (get e "product/uuid")
     :name (get e "product/name" "")
     :sku (get e "product/sku" "")
     :description (get e "product/description" "")
     :category (get e "product/category" "General")
     :price_algo (get e "product/price_algo" 0)
     :price_usdc (get e "product/price_usdc" 0)
     :status (get e "product/status" 1)
     :inventory (get e "product/inventory" 0)
     :image_url (get e "product/image_url" "")
     :created_at (get e "product/created_at")
     :updated_at (get e "product/updated_at")}))

(defn products
  "Products of a shop. Uses shop:<slug>/product:* entities; falls back to the
  legacy shop/items vector when the shop has none yet.
  Opions: {:include-hidden true} to include status 0."
  ([slug] (products slug {}))
  ([slug {:keys [include-hidden]}]
   (let [rows (query (str (shop-entity slug) "/product:") nil)
         ents (distinct (map (fn [[e _ _]] (str e)) rows))
         ps (->> ents
                 (map #(some-> (get-entity %) product-from-entity))
                 (remove nil?))
         vis (if include-hidden ps (filter #(= 1 (get % :status)) ps))]
     (if (seq ps)
       (vec (sort-by :created_at vis))
       (vec (legacy-products slug))))))

(defn product [slug puuid]
  (when-let [ent (get-entity (product-entity slug puuid))]
    (product-from-entity ent)))

(defn categories [slug]
  (let [rows (query (str (shop-entity slug) "/category:") nil)
        ents (distinct (map (fn [[e _ _]] (str e)) rows))
        cs (keep (fn [e]
                   (let [m (get-entity e)]
                     (when m {:id (get m "category/id")
                              :name (get m "category/name" "")})))
                 ents)]
    (if (seq cs)
      (vec (sort-by :name cs))
      ;; derive from product categories
      (vec (for [c (distinct (keep :category (products slug)))] {:id c :name c})))))

(defn save-product!
  "Create or update a product. p: {:uuid :name :sku :price_algo :price_usdc
  :description :category :status :inventory :image_url}. Returns the product
  map. Throws ex-info with :status 422 on validation errors (caller reports)."
  [slug p]
  (let [puuid (or (:uuid p) (rand-id))
        e (product-entity slug puuid)
        name (str/trim (str (or (:name p) "")))
        _ (when (str/blank? name) (throw (ex-info "Product name is required" {:status 422 :field :name})))
        pa (long (or (:price_algo p) 0))
        pu (long (or (:price_usdc p) 0))
        _ (when (and (<= pa 0) (<= pu 0))
            (throw (ex-info "Set at least one price (ALGO or USDC) above 0" {:status 422 :field :price})))
        t (now-tx)
        old (product slug puuid)
        rec {:uuid puuid
             :name name
             :sku (or (:sku p) (str/upper-case (str/replace name #"[^a-zA-Z0-9]+" "-")))
             :price_algo pa
             :price_usdc pu
             :description (or (:description p) "")
             :category (or (:category p) "General")
             :status (if (contains? p :status) (if (or (= 1 (:status p)) (= "1" (:status p)) (= true (:status p))) 1 0) 1)
             :inventory (if (contains? p :inventory) (long (or (:inventory p) 0)) (if old (:inventory old) 99))
             :image_url (or (:image_url p) "")
             :created_at (or (:created_at old) t)
             :updated_at t}
        datoms [[e "product/uuid" puuid]
                [e "product/name" (:name rec)]
                [e "product/sku" (:sku rec)]
                [e "product/price_algo" (:price_algo rec)]
                [e "product/price_usdc" (:price_usdc rec)]
                [e "product/description" (:description rec)]
                [e "product/category" (:category rec)]
                [e "product/status" (:status rec)]
                [e "product/inventory" (:inventory rec)]
                [e "product/image_url" (:image_url rec)]
                [e "product/shop" (shop-entity slug)]
                [e "product/created_at" (:created_at rec)]
                [e "product/updated_at" (:updated_at rec)]]
        _ (tx! (for [[ee a v] datoms] [ee a v]))
        ;; also register the category entity
        _ (when (seq (:category rec))
            (tx! [[(str (shop-entity slug) "/category:" (str/lower-case (str/replace (:category rec) #"[^a-zA-Z0-9]+" "-")))
                   "category/id" (str/lower-case (str/replace (:category rec) #"[^a-zA-Z0-9]+" "-"))]
                  [(str (shop-entity slug) "/category:" (str/lower-case (str/replace (:category rec) #"[^a-zA-Z0-9]+" "-")))
                   "category/name" (:category rec)]
                  [(str (shop-entity slug) "/category:" (str/lower-case (str/replace (:category rec) #"[^a-zA-Z0-9]+" "-")))
                   "category/shop" (shop-entity slug)]]))
        ;; first write with products present: no legacy mirror needed; the shop
        ;; page now reads product:* entities.
        ]
    rec))

(defn delete-product!
  "Hide a product by setting status 0 (its datoms stay so orders keep resolving)."
  [slug puuid]
  (tx! [[(product-entity slug puuid) "product/status" 0]
        [(product-entity slug puuid) "product/updated_at" (now-tx)]])
  true)

;; ---------------------------------------------------------------------------
;; cart (session cart stored as a datom entity cart:<uuid>)
;; ---------------------------------------------------------------------------

(defn cart-entity [cid] (str "cart:" cid))

(defn cart [cid]
  (when cid
    (when-let [ent (get-entity (cart-entity cid))]
      (let [items (or (parse-jsonish (get ent "cart/items")) [])]
        {:id cid
         :shop (str/replace (str (get ent "cart/shop" "")) #"^shop:" "")
         :items (vec (keep (fn [it] (when (map? it) {:product (get it "product")
                                                      :qty (long (or (get it "qty") 1))
                                                      :name (get it "name" "")
                                                      :sku (get it "sku" "")
                                                      :price_algo (long (or (get it "price_algo") 0))
                                                      :price_usdc (long (or (get it "price_usdc") 0))}))
                             items))}))))

(defn cart-raw [cid]
  (get-entity (cart-entity cid)))

(defn cart-save! [cid shop-slug items]
  (tx! [[(cart-entity cid) "cart/id" cid]
        [(cart-entity cid) "cart/shop" (shop-entity shop-slug)]
        [(cart-entity cid) "cart/items" (vec items)]
        [(cart-entity cid) "cart/updated_at" (now-tx)]])
  (cart cid))

(defn add-to-cart!
  "Add product (uuid) qty (default 1) to the cart. Returns the new cart."
  [cid slug puuid qty]
  (let [p (product slug puuid)
        _ (when (or (nil? p) (= 0 (:status p)))
            (throw (ex-info "Product not found" {:status 404})))
        qty (max 1 (long (or qty 1)))
        c (cart cid)
        items (vec (:items c))
        line {:product puuid :qty qty :name (:name p) :sku (:sku p)
              :price_algo (:price_algo p) :price_usdc (:price_usdc p)}
        items' (if-let [ix (first (keep-indexed (fn [i it] (when (= (:product it) puuid) i)) items))]
                 (assoc items ix (update (nth items ix) :qty + qty))
                 (conj items line))]
    (cart-save! cid slug items')))

(defn set-cart-item-qty!
  [cid slug puuid qty]
  (let [c (cart cid)
        items (vec (keep (fn [it]
                           (if (= (:product it) puuid)
                             (when (> (long qty) 0) (assoc it :qty (long qty)))
                             it))
                         (:items c)))]
    (cart-save! cid slug items)))

(defn remove-cart-item! [cid slug puuid]
  (let [c (cart cid)
        items (vec (remove #(= (:product %) puuid) (:items c)))]
    (cart-save! cid slug items)))

(defn cart-totals
  "Cart totals per asset: {:algo total-micro :usdc total-micro :qty n}"
  [c]
  (reduce (fn [acc it]
            (-> acc
                (update :algo + (* (:qty it) (:price_algo it)))
                (update :usdc + (* (:qty it) (:price_usdc it)))
                (update :qty + (:qty it))))
          {:algo 0 :usdc 0 :qty 0}
          (:items c)))

(defn order-total-for
  "Order total in micro units of `asset` from the cart."
  [c asset]
  (let [t (cart-totals c)]
    (if (= asset usdc-asset-id) (:usdc t) (:algo t))))

;; ---------------------------------------------------------------------------
;; orders — the QR direct-pay checkout writes order:<slug>/<id> entities using
;; the same shape the storefront checkout endpoint uses (order/items as
;; [[product-uuid qty] ...], order/total micro units, order/pay_asset,
;; order/pay_to, order/status paying|paid, order/tx_id).
;; ---------------------------------------------------------------------------

(defn create-order!
  "Create a 'paying' order for the cart with `asset` (0 ALGO or 31566704 USDC).
  Returns the order map."
  [slug c asset merchant]
  (let [total (order-total-for c asset)]
    (when (<= total 0)
      (throw (ex-info "Cart has no payable items in that asset" {:status 422})))
    (let [oid (rand-id)
          e (str "order:" slug "/" oid)
          t (now-tx)
          items (mapv (fn [it] [(:product it) (:qty it)]) (:items c))]
      (tx! [[e "order/shop" slug]
            [e "order/id" oid]
            [e "order/status" "paying"]
            [e "order/items" items]
            [e "order/total" total]
            [e "order/pay_asset" asset]
            [e "order/pay_to" merchant]
            [e "order/buyer" ""]
            [e "order/created_at" t]
            [e "order/updated_at" t]])
      {:id oid :shop slug :status "paying" :items items :total total
       :pay_asset asset :pay_to merchant :created_at t})))

(defn order [slug oid]
  (when-let [ent (get-entity (str "order:" slug "/" oid))]
    {:id (get ent "order/id" oid)
     :shop (get ent "order/shop" slug)
     :status (get ent "order/status" "paying")
     :items (parse-jsonish (get ent "order/items"))
     :total (long (or (get ent "order/total") 0))
     :pay_asset (long (or (get ent "order/pay_asset") 0))
     :pay_to (get ent "order/pay_to" "")
     :tx_id (get ent "order/tx_id" "")
     :created_at (get ent "order/created_at")}))
