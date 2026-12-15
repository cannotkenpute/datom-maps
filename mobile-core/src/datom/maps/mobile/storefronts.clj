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

(defn- all-recs []
  (let [d (dir)]
    (if (and d (.isDirectory d))
      (->> (.listFiles d)
           (filter #(str/ends-with? (.getName ^java.io.File %) ".edn"))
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
