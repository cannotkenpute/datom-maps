(ns datom.maps.mobile.es-common
  "Shared hiccup/html helpers for the Clojure port of EverShop's storefront UI
  and admin editor. No dependencies beyond hiccup (on the JVM classpath)."
  (:require [clojure.string :as str]
            [hiccup.core :as h]
            [hiccup.page :as page]))

(defn esc [s]
  (str (get {"&" "&amp;" "<" "&lt;" ">" "&gt;" "\"" "&quot;" "'" "&#39;"}
            (str s) (str s))))

(defn e [s] (clojure.string/escape (str (or s "")) {\& "&amp;" \< "&lt;" \> "&gt;" \" "&quot;" \' "&#39;"}))

(defn money
  "Micro units (long) -> decimal string like 0.12 (6 decimals, trimmed)."
  [micro]
  (let [n (double (or micro 0))
        v (/ n 1e6)
        s (format "%.6f" v)
        s (str/replace s #"0+$" "")
        s (str/replace s #"\.$" ".00")]
    (if (re-find #"\." s)
      (let [parts (str/split s #"\.")]
        (str (first parts) "." (let [f (second parts)]
                                 (case (count f)
                                   1 (str f "0")
                                   f))))
      (str s ".00"))))

(defn asset-name [a]
  (case (long (or a 0))
    0 "ALGO"
    31566704 "USDC"
    3804567837 "ATLS"
    (str a)))

(defn price-html
  "Price span for a product: shows ALGO and USDC prices as configured."
  [p]
  (let [pa (:price_algo p) pu (:price_usdc p)]
    [:div.product__list__price
     (when (pos? (or pa 0))
       [:span.regular-price (str (money pa) " ALGO")])
     (when (pos? (or pu 0))
       [:span.regular-price (when (pos? (or pa 0)) " · ") (str (money pu) " USDC")])]))

(defn in-stock? [p] (pos? (long (or (:inventory p) 0))))

(defn html-doc
  "Wrap body hiccup in the EverShop storefront document with the theme CSS."
  [{:keys [title css-href body-class extra-head body]}]
  (str "<!doctype html>"
       (h/html
        [:html {:lang "en"}
         [:head
          [:meta {:charset "utf-8"}]
          [:meta {:name "viewport" :content "width=device-width,initial-scale=1"}]
          [:title (e title)]
          [:link {:rel "stylesheet" :href (or css-href "/shop/assets/theme.css")}]
          (map h/raw (or extra-head []))]
         [:body {:class (or body-class "")}
          (h/raw (if (string? body) body (h/html body)))]])))
