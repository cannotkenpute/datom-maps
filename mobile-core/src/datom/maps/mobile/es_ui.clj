(ns datom.maps.mobile.es-ui
  "EverShop storefront UI — direct Clojure (hiccup) translation of the
  EverShop frontStore components used by the shop pages:
    Header / Footer / Base layout      (base/pages/frontStore/all/Base.tsx,
                                        components/frontStore/Header.tsx, Footer.tsx)
    ProductList / ProductListItemRender (catalog: product cards grid)
    ProductView + ProductForm blocks   (product page: media, name, price,
                                        description, add to cart)
    ShoppingCart                       (cart page: items, summary)
  Server-rendered; the only client JS is add-to-cart / qty / remove (forms).
  Data comes from datom.maps.mobile.es-store (datoms in the datom store)."
  (:require [clojure.string :as str]
            [hiccup.core :as h]
            [datom.maps.mobile.es-common :as c]
            [datom.maps.mobile.es-store :as s]))

(defn shop-path [slug & parts]
  (str "/shop/" slug (when (seq parts) (str "/" (str/join "/" parts)))))

(defn product-url [slug p]
  (shop-path slug "product" (or (:id p) (:uuid p))))

;; ---------------------------------------------------------------------------
;; Header / Footer (components/frontStore/Header.tsx, Footer.tsx)
;; ---------------------------------------------------------------------------

(defn header [shop cart]
  (let [n (:qty (s/cart-totals cart))]
    [:header.header.bg-background
     [:div.header__middle.page-width.flex.items-center.gap-6.py-6
      [:div.header__middle__left.flex.flex-1.justify-start.items-center
       [:nav.flex.items-center.gap-4
        [:a.text-sm.text-muted-foreground.hover:text-foreground {:href (shop-path (:slug shop))} "Home"]
        (when-let [cats (seq (s/categories (:slug shop)))]
          (for [cat cats]
            [:a.text-sm.text-muted-foreground.hover:text-foreground {:href (shop-path (:slug shop) "category" (:id cat))} (:name cat)]))]]
      [:div.header__middle__center.flex.shrink-0.justify-center.items-center
       [:a.brand.font-semibold.text-xl {:href (shop-path (:slug shop))} (:name shop)]]
      [:div.header__middle__right.flex.flex-1.justify-end.items-center.gap-3
       [:span.text-sm.text-muted-foreground (:blurb shop)]
       [:a.btn.btn-primary {:href (shop-path (:slug shop) "cart")}
        "Cart" (when (pos? n) [:span.cart-badge (str " (" n ")")])]]]]
     [:div.header__top]]))

(defn footer [shop]
  [:footer.footer.mt-20.border-t.border-border.bg-muted\\/30.pt-14.pb-8
   [:div.footer__middle.page-width.flex.flex-wrap.items-start.justify-between.gap-10
    [:div.footer__middle__left
     [:div.font-semibold (:name shop)]
     [:div.text-sm.text-muted-foreground (:blurb shop)]]
    [:div.footer__middle__right.text-sm.text-muted-foreground
     "Pay with ALGO / USDC — QR direct pay, no login."]]
   [:div.footer__bottom.mt-12.border-t.border-border.pt-6
    [:div.page-width
     [:div.copyright.text-center.text-sm.text-muted-foreground
      [:span (str "© " (:name shop) " · " (or (:owner shop) ""))]
      [:span {:aria-hidden "true"} " · "]
      [:a.underline-offset-4.hover:text-foreground.hover:underline {:href "/"} "datom.maps"]]]]])

(defn layout
  "EverShop Base layout: Header, content area, Footer. `content` is hiccup."
  [{:keys [shop cart title content active]}]
  (let [slug (:slug shop)]
    (c/html-doc
     {:title (str title " — " (:name shop))
      :body-class "storefront"
      :body
      [:div.flex.flex-col.min-h-screen
       (header shop cart)
       [:main.page-width.min-h-36.flex-1 content]
       (footer shop)]})))

;; ---------------------------------------------------------------------------
;; Product list (components/frontStore/catalog/ProductList.tsx,
;; ProductListItemRender.tsx, ProductListAddToCart.tsx)
;; ---------------------------------------------------------------------------

(defn product-card [shop p]
  [:div.product__list__item__inner.group.overflow-hidden
   [:a.product__list__link.block {:href (product-url shop p)}
    [:div.product__list__image.overflow-hidden.flex.w-full.justify-center
     (if (seq (:image_url p))
       [:img {:src (:image_url p) :alt (:name p) :width 120 :height 120
              :class "transition-transform duration-500 ease-in-out group-hover:scale-110"}]
       [:div.product__no__thumbnail.flex.items-center.justify-center
        [:span.text-2xl {:style "width:120px;height:120px;display:flex;align-items:center;justify-content:center;background:var(--muted);border-radius:8px"} ""]])]
    [:div.product__list__info.mt-3
     [:h3.product__list__name.h5.font-medium (:name p)]
     [:div.product__list__price
      (when (pos? (long (or (:price_algo p) 0)))
        [:span.regular-price (str (c/money (:price_algo p)) " ALGO")])
      (when (pos? (long (or (:price_usdc p) 0)))
        [:span.regular-price (when (pos? (long (or (:price_algo p) 0))) " · ") (str (c/money (:price_usdc p)) " USDC")])]]]
   (when (pos? (long (or (:status p) 1)))
     [:div.product__list__actions.p-4
      [:form {:method "POST" :action (shop-path (:slug shop) "cart" "add")}
       [:input {:type "hidden" :name "product" :value (:id p)}]
       [:input {:type "hidden" :name "qty" :value "1"}]
       [:button.btn.btn-primary.w-full {:type "submit"} "Add to Cart"]]])])

(defn product-list
  "ProductList component: grid of product cards (4 cols)."
  ([shop products] (product-list shop products {}))
  ([shop products {:keys [empty-message]}]
   (if (seq products)
     [:div.product__list.grid.grid-cols-1.gap-5.sm\\:grid-cols-2.md\\:grid-cols-3.lg\\:grid-cols-4
      (for [p products] (product-card shop p))]
     [:div.product__list__empty.text-center.py-12.text-muted-foreground
      (or empty-message "No products found")])))

;; ---------------------------------------------------------------------------
;; Product view page (catalog/pages/frontStore/productView/*)
;; ---------------------------------------------------------------------------

(defn product-view [shop p]
  [:div.product__detail
   [:div.product__page__top]
   [:div.product__page__middle
    [:div.grid.grid-cols-1.gap-7.md\\:grid-cols-2
     [:div.product__detail__left
      (if (seq (:image_url p))
        [:img {:src (:image_url p) :alt (:name p) :class "w-full rounded-lg"}]
        [:div.product__no__thumbnail.flex.items-center.justify-center.rounded-lg
         [:span.text-6xl {:style "min-height:280px;display:flex;align-items:center;justify-content:center;background:var(--muted);border-radius:12px"} ""]])]
     [:div.product__detail__right
      [:h1.product__name.text-2xl.font-semibold (:name p)]
      [:div.product__sku.text-sm.text-muted-foreground (:sku p)]
      [:div.product__price.mt-3
       (when (pos? (long (or (:price_algo p) 0)))
         [:span.regular-price.text-xl.font-bold (str (c/money (:price_algo p)) " ALGO")])
       (when (pos? (long (or (:price_usdc p) 0)))
         [:span.regular-price.text-xl.font-bold (when (pos? (long (or (:price_algo p) 0))) " · ") (str (c/money (:price_usdc p)) " USDC")])]
      [:div.product__stock.mt-2
       (if (c/in-stock? p)
         [:span.text-green-600.text-sm.font-medium "In Stock"]
         [:span.text-red-600.text-sm.font-medium "Out of Stock"])]
      [:form#productForm.mt-6 {:method "POST" :action (shop-path (:slug shop) "cart" "add")}
       [:input {:type "hidden" :name "product" :value (:id p)}]
       [:div.mt-6.space-y-3
        [:label.block.text-sm.font-medium "Quantity"]
        [:input.field.w-24 {:type "number" :name "qty" :value "1" :min 1 :max (max 1 (long (or (:inventory p) 1)))}]
        [:button.btn.btn-primary {:type "submit" :disabled (when-not (c/in-stock? p) "disabled")} "Add to Cart"]]]]]]
    [:div.product__single__description.mt-8
     [:h2.text-lg.font-semibold "Description"]
     [:p.text-muted-foreground (:description p)]]]
   [:div.product__page__bottom]])

;; ---------------------------------------------------------------------------
;; Cart page (checkout/pages/frontStore/cart/*, components/frontStore/cart/*)
;; ---------------------------------------------------------------------------

(defn cart-line [shop it]
  (let [p (s/product (:slug shop) (:product it))]
    [:div.cart__item.flex.items-center.gap-4.border-b.border-border.py-4
     [:div.cart__item__info.flex-1
      [:div.cart__item__name.font-medium (or (:name it) (:name p) (:product it))]
      [:div.cart__item__sku.text-sm.text-muted-foreground (or (:sku it) (:sku p) "")]
      [:div.cart__item__price.text-sm.text-muted-foreground
       (when (pos? (long (or (:price_algo it) 0))) (str (c/money (:price_algo it)) " ALGO"))
       (when (pos? (long (or (:price_usdc it) 0)))
         (str (when (pos? (long (or (:price_algo it) 0))) " · ") (c/money (:price_usdc it)) " USDC"))]]
     [:form.flex.items-center.gap-2 {:method "POST" :action (shop-path (:slug shop) "cart" "qty")}
      [:input {:type "hidden" :name "product" :value (:product it)}]
      [:input.field.w-16 {:type "number" :name "qty" :value (:qty it) :min 0}]
      [:button.btn.btn-sm {:type "submit"} "Update"]]
     [:form {:method "POST" :action (shop-path (:slug shop) "cart" "remove")}
      [:input {:type "hidden" :name "product" :value (:product it)}]
      [:button.btn.btn-sm.text-destructive {:type "submit"} "Remove"]]]))
