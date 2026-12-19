(ns datom.maps.mobile.geo
  "IPv4 → ISO-3166 country code lookup from a compact binary range table.

  The table is a file: 4-byte little-endian count, then `count` records of
  {start u32 big-endian, end u32 big-endian, 2 ASCII country bytes} sorted by
  start. Built from the ipdeny.com per-country blocks (all-zones) by
  scripts/build-geo.py. It is memory-mapped and binary-searched, so looking
  up a client IP costs no heap and no network call — and the client IP is
  never stored anywhere.

  Set DATOM_GEO_IPV4 to override the table path."
  (:import (java.io RandomAccessFile)
           (java.nio MappedByteBuffer)
           (java.nio.channels FileChannel$MapMode)))

(def ^:private table-path
  (delay (or (System/getenv "DATOM_GEO_IPV4")
             "/opt/datom-maps/geo/geo-ipv4.bin")))

(def ^:private table
  (delay
    (try
      (let [f (java.io.File. ^String @table-path)]
        (when (.exists f)
          (let [raf (RandomAccessFile. f "r")
                ch (.getChannel raf)
                buf (.map ch FileChannel$MapMode/READ_ONLY 0 (.size ch))
                b0 (bit-and (long (.get ^MappedByteBuffer buf 0)) 0xff)
                b1 (bit-and (long (.get ^MappedByteBuffer buf 1)) 0xff)
                b2 (bit-and (long (.get ^MappedByteBuffer buf 2)) 0xff)
                b3 (bit-and (long (.get ^MappedByteBuffer buf 3)) 0xff)
                n (+ b0 (bit-shift-left b1 8) (bit-shift-left b2 16) (bit-shift-left b3 24))]
            {:buf buf :count (long n) :record-size 10 :offset 4})))
      (catch Exception _ nil))))

(defn- u32-be [^MappedByteBuffer b ^long off]
  (long (+ (bit-shift-left (bit-and (long (.get b (int off))) 0xff) 24)
           (bit-shift-left (bit-and (long (.get b (int (+ off 1)))) 0xff) 16)
           (bit-shift-left (bit-and (long (.get b (int (+ off 2)))) 0xff) 8)
           (bit-and (long (.get b (int (+ off 3)))) 0xff))))

(defn- ip->int [s]
  (when (and (string? s) (re-matches #"\d{1,3}(\.\d{1,3}){3}" s))
    (let [parts (mapv #(parse-long %) (clojure.string/split s #"\."))]
      (when (every? #(and (some? %) (<= 0 % 255)) parts)
        (+ (bit-shift-left (nth parts 0) 24)
           (bit-shift-left (nth parts 1) 16)
           (bit-shift-left (nth parts 2) 8)
           (nth parts 3))))))

(defn country-for-ip
  "ISO-3166-alpha2 code (e.g. \"US\") for an IPv4 string, or nil when unknown."
  [ip]
  (when-let [{:keys [^MappedByteBuffer buf count ^long record-size ^long offset]} @table]
    (when-let [v (ip->int ip)]
      (let [v (long v)
            n (long count)]
        (loop [lo 0 hi (dec n) ans nil]
          (if (<= lo hi)
            (let [mid (quot (+ lo hi) 2)
                  base (+ offset (* mid record-size))
                  start (u32-be buf base)
                  end (u32-be buf (+ base 4))]
              (cond
                (< v start) (recur lo (dec mid) ans)
                (> v end) (recur (inc mid) hi ans)
                :else (let [c1 (char (.get buf (int (+ base 8))))
                            c2 (char (.get buf (int (+ base 9))))]
                        (str c1 c2))))
            (when ans (clojure.string/trim ans))))))))
