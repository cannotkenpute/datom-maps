//
//  OSMMapView.swift
//  DatomMaps
//
//  Pure-Swift OpenStreetMap tile & gesture map engine (zero Apple MapKit).
//  Matches the Web Leaflet experience: Standard OSM, Satellite (Esri),
//  Terrain (OpenTopoMap), Humanitarian (HOT), Cycle, and Dark mode;
//  category-colored POI dots, community dots, street-level labels,
//  pulsing GPS dot + accuracy ring, OSRM route casing/polyline,
//  dashed measure-distance overlay, dropped pin, and attribution pill.
//

import SwiftUI
import UIKit
import CoreLocation
import CoreGraphics
import QuartzCore
import CoreImage

// MARK: - Bounds & Controller

struct OSMMapBounds: Equatable {
    let south: Double
    let west: Double
    let north: Double
    let east: Double

    func contains(_ coord: CLLocationCoordinate2D, pad: Double = 0.0) -> Bool {
        let dLat = (north - south) * pad
        let dLon = (east - west) * pad
        return coord.latitude >= (south - dLat) &&
               coord.latitude <= (north + dLat) &&
               coord.longitude >= (west - dLon) &&
               coord.longitude <= (east + dLon)
    }

    var bboxQuery: String {
        let s = max(-85.0, south)
        let n = min(85.0, north)
        let w = max(-180.0, west)
        let e = min(180.0, east)
        return String(format: "%.4f,%.4f,%.4f,%.4f", s, w, n, e)
    }
}

@MainActor
final class OSMMapController: ObservableObject {
    fileprivate weak var mapView: OSMMapUIView?

    @Published var center: CLLocationCoordinate2D = CLLocationCoordinate2D(latitude: 39.9526, longitude: -75.1592)
    @Published var zoom: Double = 14.5
    @Published var bounds: OSMMapBounds = OSMMapBounds(south: 39.93, west: -75.18, north: 39.97, east: -75.13)

    func flyTo(_ coordinate: CLLocationCoordinate2D, zoom targetZoom: Double = 16.0) {
        mapView?.flyTo(coordinate: coordinate, zoom: targetZoom)
    }

    func zoomBy(_ delta: Double) {
        mapView?.zoomBy(delta)
    }

    func fitBounds(_ coordinates: [CLLocationCoordinate2D], maxZoom: Double = 16.0) {
        mapView?.fitBounds(coordinates: coordinates, maxZoom: maxZoom)
    }
}

// MARK: - SwiftUI Wrapper

struct OSMMapView: UIViewRepresentable {
    let controller: OSMMapController
    let places: [Place]
    let communityPlaces: [Place]
    let selectedPlaceId: String?
    let mapLayer: OSMMapLayer
    let darkMap: Bool
    let userLocation: CLLocation?
    let routeCoordinates: [CLLocationCoordinate2D]
    let measureCoordinates: [CLLocationCoordinate2D]
    let droppedPin: CLLocationCoordinate2D?

    var onSelectPlace: (Place) -> Void
    var onMapTap: (CLLocationCoordinate2D) -> Void
    var onMapLongPress: (CLLocationCoordinate2D) -> Void
    var onCameraIdle: (CLLocationCoordinate2D, Double, OSMMapBounds) -> Void
    var onAttributionTap: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self)
    }

    func makeUIView(context: Context) -> OSMMapUIView {
        let view = OSMMapUIView(frame: .zero)
        controller.mapView = view
        view.centerCoordinate = controller.center
        view.exactZoom = controller.zoom
        view.mapLayer = mapLayer
        view.darkMap = darkMap

        view.onSelectPlace = { place in
            context.coordinator.parent.onSelectPlace(place)
        }
        view.onMapTap = { coord in
            context.coordinator.parent.onMapTap(coord)
        }
        view.onMapLongPress = { coord in
            context.coordinator.parent.onMapLongPress(coord)
        }
        view.onCameraIdle = { [weak controller] center, zoom, bounds in
            DispatchQueue.main.async {
                controller?.center = center
                controller?.zoom = zoom
                controller?.bounds = bounds
                context.coordinator.parent.onCameraIdle(center, zoom, bounds)
            }
        }
        view.onAttributionTap = {
            context.coordinator.parent.onAttributionTap()
        }
        return view
    }

    func updateUIView(_ uiView: OSMMapUIView, context: Context) {
        context.coordinator.parent = self
        controller.mapView = uiView

        uiView.updateState(
            places: places,
            communityPlaces: communityPlaces,
            selectedPlaceId: selectedPlaceId,
            mapLayer: mapLayer,
            darkMap: darkMap,
            userLocation: userLocation,
            routeCoordinates: routeCoordinates,
            measureCoordinates: measureCoordinates,
            droppedPin: droppedPin
        )
    }

    final class Coordinator {
        var parent: OSMMapView
        init(parent: OSMMapView) {
            self.parent = parent
        }
    }
}

// MARK: - Tile Store (Shared Memory + Disk Cache + Dark Mode Filter)

private final class OSMTileLoader {
    static let shared = OSMTileLoader()

    let cache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.countLimit = 600
        return c
    }()

    let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.httpMaximumConnectionsPerHost = 8
        config.httpAdditionalHeaders = [
            "User-Agent": "DatomMaps/1.0 (iOS; OpenStreetMap)"
        ]
        config.requestCachePolicy = .useProtocolCachePolicy
        config.urlCache = URLCache(
            memoryCapacity: 24 * 1024 * 1024,
            diskCapacity: 100 * 1024 * 1024,
            diskPath: "datom-osm-tiles"
        )
        return URLSession(configuration: config)
    }()

    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let processQueue = DispatchQueue(label: "com.datom.maps.osm.tiles", qos: .userInitiated, attributes: .concurrent)

    func darkStyle(image: UIImage) -> UIImage {
        guard let cg = image.cgImage else { return image }
        let ci = CIImage(cgImage: cg)
        guard let invert = CIFilter(name: "CIColorInvert") else { return image }
        invert.setValue(ci, forKey: kCIInputImageKey)
        guard let inverted = invert.outputImage else { return image }

        let hue = CIFilter(name: "CIHueAdjust")
        hue?.setValue(inverted, forKey: kCIInputImageKey)
        hue?.setValue(Double.pi, forKey: kCIInputAngleKey)
        let hued = hue?.outputImage ?? inverted

        let controls = CIFilter(name: "CIColorControls")
        controls?.setValue(hued, forKey: kCIInputImageKey)
        controls?.setValue(-0.04, forKey: kCIInputBrightnessKey)
        controls?.setValue(0.92, forKey: kCIInputContrastKey)
        let finalCI = controls?.outputImage ?? hued

        guard let outCG = ciContext.createCGImage(finalCI, from: ci.extent) else { return image }
        return UIImage(cgImage: outCG, scale: image.scale, orientation: image.imageOrientation)
    }

    func fetch(layer: OSMMapLayer, dark: Bool, z: Int, x: Int, y: Int, completion: @escaping (UIImage?) -> Void) {
        let applyDark = dark && layer != .satellite
        let key = "\(layer.rawValue)\(applyDark ? "-dark" : "")/\(z)/\(x)/\(y)" as NSString
        if let hit = cache.object(forKey: key) {
            completion(hit)
            return
        }
        let rawKey = "\(layer.rawValue)/\(z)/\(x)/\(y)" as NSString
        if applyDark, let rawHit = cache.object(forKey: rawKey) {
            processQueue.async {
                let styled = self.darkStyle(image: rawHit)
                self.cache.setObject(styled, forKey: key)
                DispatchQueue.main.async { completion(styled) }
            }
            return
        }

        guard let url = layer.tileURL(z: z, x: x, y: y) else {
            completion(nil)
            return
        }

        var req = URLRequest(url: url)
        req.setValue("DatomMaps/1.0 (iOS; OpenStreetMap)", forHTTPHeaderField: "User-Agent")

        session.dataTask(with: req) { data, response, error in
            let status = (response as? HTTPURLResponse)?.statusCode ?? 200
            guard error == nil, status == 200, let data, !data.isEmpty,
                  let decoded = UIImage(data: data) else {
                DispatchQueue.main.async { completion(nil) }
                return
            }
            self.processQueue.async {
                let prepared = decoded.preparingForDisplay() ?? decoded
                self.cache.setObject(prepared, forKey: rawKey)
                let output: UIImage
                if applyDark {
                    let styled = self.darkStyle(image: prepared)
                    self.cache.setObject(styled, forKey: key)
                    output = styled
                } else {
                    output = prepared
                }
                DispatchQueue.main.async { completion(output) }
            }
        }.resume()
    }

    func cachedParentPreview(layer: OSMMapLayer, dark: Bool, z: Int, x: Int, y: Int) -> UIImage? {
        guard z > 2 else { return nil }
        let applyDark = dark && layer != .satellite
        let pKey = "\(layer.rawValue)\(applyDark ? "-dark" : "")/\(z - 1)/\(x >> 1)/\(y >> 1)" as NSString
        guard let parent = cache.object(forKey: pKey), let cg = parent.cgImage else { return nil }
        let pw = CGFloat(cg.width)
        let ph = CGFloat(cg.height)
        let cropRect = CGRect(
            x: CGFloat(x & 1) * (pw / 2.0),
            y: CGFloat(y & 1) * (ph / 2.0),
            width: pw / 2.0,
            height: ph / 2.0
        )
        guard let sub = cg.cropping(to: cropRect) else { return nil }
        return UIImage(cgImage: sub)
    }
}

// MARK: - OSMMapUIView (Core OpenStreetMap UIKit Canvas)

final class OSMMapUIView: UIView {
    private let tileSize: CGFloat = 256.0
    private let minZoom: Double = 2.0
    private let maxZoom: Double = 19.0

    var centerCoordinate = CLLocationCoordinate2D(latitude: 39.9526, longitude: -75.1592)
    var exactZoom: Double = 14.5
    var mapLayer: OSMMapLayer = .standard
    var darkMap: Bool = false

    var onSelectPlace: ((Place) -> Void)?
    var onMapTap: ((CLLocationCoordinate2D) -> Void)?
    var onMapLongPress: ((CLLocationCoordinate2D) -> Void)?
    var onCameraIdle: ((CLLocationCoordinate2D, Double, OSMMapBounds) -> Void)?
    var onAttributionTap: (() -> Void)?

    private var places: [Place] = []
    private var communityPlaces: [Place] = []
    private var selectedPlaceId: String?
    private var userLocation: CLLocation?
    private var routeCoordinates: [CLLocationCoordinate2D] = []
    private var measureCoordinates: [CLLocationCoordinate2D] = []
    private var droppedPin: CLLocationCoordinate2D?

    private let canvas = UIView()
    private let tileView = UIView()
    private let overlayView = UIView()
    private let markerView = UIView()

    private var tiles: [String: UIImageView] = [:]
    private var inFlight: Set<String> = []
    private var placeByButtonTag: [Int: Place] = [:]

    private let routeCasingLayer = CAShapeLayer()
    private let routeLayer = CAShapeLayer()
    private let measureLineLayer = CAShapeLayer()
    private let measureDotsLayer = CAShapeLayer()
    private let userAccRing = UIView()
    private let userPulseRing = UIView()
    private let userDot = UIView()
    private let droppedPinView = UIView()
    private let attributionButton = UIButton(type: .system)

    private var panOrigin: CGPoint = .zero
    private var pinchFocal: CGPoint = .zero
    private var pinchAnchorCoord = CLLocationCoordinate2D(latitude: 0, longitude: 0)
    private var pinchStartZoom: Double = 14.0
    private var lastLayoutSize: CGSize = .zero
    private var lastMarkerSignature: String = ""
    private var didEmitInitialCamera = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        setup()
    }

    private func setup() {
        clipsToBounds = true
        backgroundColor = UIColor(hex: 0xe8ecef)

        canvas.clipsToBounds = false
        addSubview(canvas)

        tileView.clipsToBounds = false
        tileView.isUserInteractionEnabled = false
        canvas.addSubview(tileView)

        overlayView.clipsToBounds = false
        overlayView.isUserInteractionEnabled = false
        canvas.addSubview(overlayView)

        markerView.clipsToBounds = false
        canvas.addSubview(markerView)

        routeCasingLayer.fillColor = UIColor.clear.cgColor
        routeCasingLayer.strokeColor = UIColor.white.withAlphaComponent(0.95).cgColor
        routeCasingLayer.lineWidth = 9
        routeCasingLayer.lineCap = .round
        routeCasingLayer.lineJoin = .round
        overlayView.layer.addSublayer(routeCasingLayer)

        routeLayer.fillColor = UIColor.clear.cgColor
        routeLayer.strokeColor = UIColor(hex: 0x1a73e8).withAlphaComponent(0.95).cgColor
        routeLayer.lineWidth = 5
        routeLayer.lineCap = .round
        routeLayer.lineJoin = .round
        overlayView.layer.addSublayer(routeLayer)

        measureLineLayer.fillColor = UIColor.clear.cgColor
        measureLineLayer.strokeColor = UIColor(hex: 0x202124).cgColor
        measureLineLayer.lineWidth = 3
        measureLineLayer.lineDashPattern = [6, 6]
        measureLineLayer.lineCap = .round
        overlayView.layer.addSublayer(measureLineLayer)

        measureDotsLayer.fillColor = UIColor.white.cgColor
        measureDotsLayer.strokeColor = UIColor(hex: 0x202124).cgColor
        measureDotsLayer.lineWidth = 2
        overlayView.layer.addSublayer(measureDotsLayer)

        // Pulsing blue "You are here" dot (matching Web .loc-pulse)
        userAccRing.backgroundColor = UIColor(hex: 0x0a5cd1).withAlphaComponent(0.14)
        userAccRing.layer.borderColor = UIColor(hex: 0x0a5cd1).withAlphaComponent(0.35).cgColor
        userAccRing.layer.borderWidth = 1
        userAccRing.isHidden = true
        overlayView.addSubview(userAccRing)

        userPulseRing.backgroundColor = UIColor(hex: 0x0a5cd1).withAlphaComponent(0.32)
        userPulseRing.bounds = CGRect(x: 0, y: 0, width: 22, height: 22)
        userPulseRing.layer.cornerRadius = 11
        userPulseRing.isHidden = true
        overlayView.addSubview(userPulseRing)

        userDot.backgroundColor = UIColor(hex: 0x0a5cd1)
        userDot.bounds = CGRect(x: 0, y: 0, width: 16, height: 16)
        userDot.layer.cornerRadius = 8
        userDot.layer.borderWidth = 3
        userDot.layer.borderColor = UIColor.white.cgColor
        userDot.layer.shadowColor = UIColor.black.cgColor
        userDot.layer.shadowOpacity = 0.35
        userDot.layer.shadowRadius = 3
        userDot.layer.shadowOffset = CGSize(width: 0, height: 1)
        userDot.isHidden = true
        overlayView.addSubview(userDot)

        // Dropped pin marker
        droppedPinView.bounds = CGRect(x: 0, y: 0, width: 26, height: 26)
        droppedPinView.backgroundColor = UIColor(hex: 0x0a5cd1)
        droppedPinView.layer.cornerRadius = 13
        droppedPinView.layer.borderWidth = 3
        droppedPinView.layer.borderColor = UIColor.white.cgColor
        droppedPinView.layer.shadowColor = UIColor.black.cgColor
        droppedPinView.layer.shadowOpacity = 0.35
        droppedPinView.layer.shadowRadius = 4
        droppedPinView.layer.shadowOffset = CGSize(width: 0, height: 2)
        let inner = UIView(frame: CGRect(x: 9, y: 9, width: 8, height: 8))
        inner.backgroundColor = .white
        inner.layer.cornerRadius = 4
        droppedPinView.addSubview(inner)
        droppedPinView.isHidden = true
        overlayView.addSubview(droppedPinView)

        // Attribution pill (bottom-right, matching Leaflet attribution)
        attributionButton.setTitle("© datom.maps · OSM", for: .normal)
        attributionButton.titleLabel?.font = .systemFont(ofSize: 10.5, weight: .semibold)
        attributionButton.setTitleColor(UIColor(hex: 0x5f6b78), for: .normal)
        attributionButton.backgroundColor = UIColor.white.withAlphaComponent(0.86)
        attributionButton.layer.cornerRadius = 6
        attributionButton.contentEdgeInsets = UIEdgeInsets(top: 3, left: 8, bottom: 3, right: 8)
        attributionButton.addTarget(self, action: #selector(handleAttributionTap), for: .touchUpInside)
        addSubview(attributionButton)

        // Gestures
        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.maximumNumberOfTouches = 1
        addGestureRecognizer(pan)

        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(handlePinch(_:)))
        addGestureRecognizer(pinch)

        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap(_:)))
        doubleTap.numberOfTapsRequired = 2
        addGestureRecognizer(doubleTap)

        let singleTap = UITapGestureRecognizer(target: self, action: #selector(handleSingleTap(_:)))
        singleTap.numberOfTapsRequired = 1
        singleTap.require(toFail: doubleTap)
        singleTap.cancelsTouchesInView = false
        addGestureRecognizer(singleTap)

        let twoFingerTap = UITapGestureRecognizer(target: self, action: #selector(handleTwoFingerTap(_:)))
        twoFingerTap.numberOfTouchesRequired = 2
        addGestureRecognizer(twoFingerTap)

        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
        longPress.minimumPressDuration = 0.55
        addGestureRecognizer(longPress)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let attrSize = attributionButton.intrinsicContentSize
        attributionButton.frame = CGRect(
            x: bounds.width - attrSize.width - 10,
            y: bounds.height - attrSize.height - safeAreaInsets.bottom - 8,
            width: attrSize.width,
            height: attrSize.height
        )

        if canvas.transform.isIdentity && bounds.size != lastLayoutSize && bounds.width > 0 && bounds.height > 0 {
            lastLayoutSize = bounds.size
            canvas.frame = bounds
            tileView.transform = .identity
            tileView.frame = bounds
            overlayView.frame = bounds
            markerView.frame = bounds
            redraw(rebuildMarkers: true)
            if !didEmitInitialCamera {
                didEmitInitialCamera = true
                emitCameraIdle()
            }
        }
    }

    // MARK: State Updates from SwiftUI

    func updateState(
        places: [Place],
        communityPlaces: [Place],
        selectedPlaceId: String?,
        mapLayer: OSMMapLayer,
        darkMap: Bool,
        userLocation: CLLocation?,
        routeCoordinates: [CLLocationCoordinate2D],
        measureCoordinates: [CLLocationCoordinate2D],
        droppedPin: CLLocationCoordinate2D?
    ) {
        let layerChanged = (self.mapLayer != mapLayer) || (self.darkMap != darkMap)
        let markersChanged = self.places != places ||
            self.communityPlaces != communityPlaces ||
            self.selectedPlaceId != selectedPlaceId

        self.places = places
        self.communityPlaces = communityPlaces
        self.selectedPlaceId = selectedPlaceId
        self.mapLayer = mapLayer
        self.darkMap = darkMap
        self.userLocation = userLocation
        self.routeCoordinates = routeCoordinates
        self.measureCoordinates = measureCoordinates
        self.droppedPin = droppedPin

        backgroundColor = (darkMap && mapLayer != .satellite) ? UIColor(hex: 0x1b1f24) : UIColor(hex: 0xe8ecef)

        if layerChanged {
            for view in tiles.values { view.removeFromSuperview() }
            tiles.removeAll()
            inFlight.removeAll()
        }

        redraw(rebuildMarkers: markersChanged || layerChanged)
    }

    // MARK: Camera API

    func flyTo(coordinate: CLLocationCoordinate2D, zoom targetZoom: Double) {
        let clamped = min(maxZoom, max(minZoom, targetZoom))
        canvas.layer.removeAllAnimations()
        canvas.transform = .identity
        centerCoordinate = CLLocationCoordinate2D(
            latitude: max(-85.0, min(85.0, coordinate.latitude)),
            longitude: wrapLongitude(coordinate.longitude)
        )
        exactZoom = clamped
        redraw(rebuildMarkers: true)
        canvas.transform = CGAffineTransform(scaleX: 0.90, y: 0.90)
        UIView.animate(
            withDuration: 0.24,
            delay: 0,
            options: [.curveEaseOut, .allowUserInteraction],
            animations: { self.canvas.transform = .identity },
            completion: nil
        )
        emitCameraIdle()
    }

    func zoomBy(_ delta: Double) {
        let next = min(maxZoom, max(minZoom, exactZoom.rounded() + delta))
        guard abs(next - exactZoom) >= 0.05 else { return }
        let scale = CGFloat(pow(2.0, next - exactZoom))
        canvas.layer.removeAllAnimations()
        UIView.animate(
            withDuration: 0.20,
            delay: 0,
            options: [.curveEaseOut, .allowUserInteraction],
            animations: {
                self.canvas.transform = CGAffineTransform(scaleX: scale, y: scale)
            },
            completion: { finished in
                guard finished else { return }
                self.canvas.transform = .identity
                self.exactZoom = next
                self.redraw(rebuildMarkers: true)
                self.emitCameraIdle()
            }
        )
    }

    func fitBounds(coordinates: [CLLocationCoordinate2D], maxZoom cap: Double = 16.0) {
        guard !coordinates.isEmpty else { return }
        if coordinates.count == 1 {
            flyTo(coordinate: coordinates[0], zoom: min(cap, 15.5))
            return
        }
        var minLat = 90.0, maxLat = -90.0, minLon = 180.0, maxLon = -180.0
        for c in coordinates {
            minLat = min(minLat, c.latitude)
            maxLat = max(maxLat, c.latitude)
            minLon = min(minLon, c.longitude)
            maxLon = max(maxLon, c.longitude)
        }
        let center = CLLocationCoordinate2D(latitude: (minLat + maxLat) / 2.0, longitude: (minLon + maxLon) / 2.0)
        let w = max(bounds.width - 80, 120)
        let h = max(bounds.height - 180, 120)
        let lonFrac = max((maxLon - minLon) / 360.0, 0.0005)
        let latFrac = max((mercatorY(maxLat) - mercatorY(minLat)).magnitude, 0.0005)
        let zoomX = log2(Double(w) / (Double(tileSize) * lonFrac))
        let zoomY = log2(Double(h) / (Double(tileSize) * latFrac))
        let targetZoom = min(cap, max(minZoom, min(zoomX, zoomY)))
        flyTo(coordinate: center, zoom: targetZoom)
    }

    // MARK: Web Mercator Projection

    private func mercatorY(_ lat: Double) -> Double {
        let clamped = min(85.05112878, max(-85.05112878, lat))
        let rad = clamped * .pi / 180.0
        return (1.0 - log(tan(rad) + 1.0 / cos(rad)) / .pi) / 2.0
    }

    private func project(_ coord: CLLocationCoordinate2D, zoom z: Double) -> CGPoint {
        let n = pow(2.0, z)
        let x = (coord.longitude + 180.0) / 360.0 * n
        let y = mercatorY(coord.latitude) * n
        return CGPoint(x: CGFloat(x) * tileSize, y: CGFloat(y) * tileSize)
    }

    private func pointOnView(for coord: CLLocationCoordinate2D) -> CGPoint {
        let centerPx = project(centerCoordinate, zoom: exactZoom)
        let ptPx = project(coord, zoom: exactZoom)
        return CGPoint(
            x: ptPx.x - centerPx.x + bounds.width / 2.0,
            y: ptPx.y - centerPx.y + bounds.height / 2.0
        )
    }

    private func coordinate(for point: CGPoint) -> CLLocationCoordinate2D {
        let centerPx = project(centerCoordinate, zoom: exactZoom)
        let n = pow(2.0, exactZoom)
        let x = Double(centerPx.x + (point.x - bounds.width / 2.0))
        let y = Double(centerPx.y + (point.y - bounds.height / 2.0))
        let lon = wrapLongitude(x / (Double(tileSize) * n) * 360.0 - 180.0)
        let merc = .pi * (1.0 - 2.0 * y / (Double(tileSize) * n))
        let lat = atan(sinh(merc)) * 180.0 / .pi
        return CLLocationCoordinate2D(latitude: max(-85.0, min(85.0, lat)), longitude: lon)
    }

    private func currentBounds() -> OSMMapBounds {
        let nw = coordinate(for: CGPoint(x: 0, y: 0))
        let se = coordinate(for: CGPoint(x: bounds.width, y: bounds.height))
        return OSMMapBounds(south: se.latitude, west: nw.longitude, north: nw.latitude, east: se.longitude)
    }

    private func wrapLongitude(_ lon: Double) -> Double {
        var v = lon
        while v > 180.0 { v -= 360.0 }
        while v < -180.0 { v += 360.0 }
        return v
    }

    // MARK: Rendering

    private func redraw(rebuildMarkers: Bool) {
        guard bounds.width > 1, bounds.height > 1 else { return }

        let tileZ = Int(min(maxZoom, max(minZoom, exactZoom.rounded())))
        let fracScale = CGFloat(pow(2.0, exactZoom - Double(tileZ)))

        tileView.transform = .identity
        tileView.frame = bounds
        let tileCenter = project(centerCoordinate, zoom: Double(tileZ))
        let n = 1 << tileZ
        let halfW = (bounds.width / 2.0) / max(0.5, fracScale)
        let halfH = (bounds.height / 2.0) / max(0.5, fracScale)

        let minX = Int(floor((tileCenter.x - halfW) / tileSize)) - 1
        let maxX = Int(floor((tileCenter.x + halfW) / tileSize)) + 1
        let minY = max(0, Int(floor((tileCenter.y - halfH) / tileSize)) - 1)
        let maxY = min(n - 1, Int(floor((tileCenter.y + halfH) / tileSize)) + 1)

        var keep = Set<String>()
        if minX <= maxX && minY <= maxY {
            for x in minX...maxX {
                for y in minY...maxY {
                    let tx = ((x % n) + n) % n
                    let key = "\(tileZ)/\(tx)/\(y)"
                    keep.insert(key)
                    let iv: UIImageView
                    if let existing = tiles[key] {
                        iv = existing
                    } else {
                        let fresh = UIImageView(frame: .zero)
                        fresh.contentMode = .scaleToFill
                        fresh.backgroundColor = (darkMap && mapLayer != .satellite) ? UIColor(hex: 0x20252b) : UIColor(hex: 0xe6eaee)
                        tileView.addSubview(fresh)
                        tiles[key] = fresh
                        iv = fresh
                    }
                    iv.frame = CGRect(
                        x: CGFloat(x) * tileSize - tileCenter.x + bounds.width / 2.0,
                        y: CGFloat(y) * tileSize - tileCenter.y + bounds.height / 2.0,
                        width: tileSize + 0.5,
                        height: tileSize + 0.5
                    )
                    requestTile(z: tileZ, x: tx, y: y, key: key, imageView: iv)
                }
            }
        }

        for (key, iv) in tiles where !keep.contains(key) {
            iv.removeFromSuperview()
            tiles.removeValue(forKey: key)
        }

        if abs(fracScale - 1.0) > 0.001 {
            tileView.transform = CGAffineTransform(scaleX: fracScale, y: fracScale)
        }

        redrawOverlays()
        redrawMarkers(force: rebuildMarkers)
    }

    private func requestTile(z: Int, x: Int, y: Int, key: String, imageView: UIImageView) {
        if imageView.tag == 2 && imageView.image != nil { return }
        if imageView.image == nil, let preview = OSMTileLoader.shared.cachedParentPreview(layer: mapLayer, dark: darkMap, z: z, x: x, y: y) {
            imageView.image = preview
            imageView.tag = 1
        }
        let flightKey = "\(mapLayer.rawValue)-\(darkMap ? 1 : 0)/\(key)"
        guard !inFlight.contains(flightKey) else { return }
        inFlight.insert(flightKey)
        let currentLayer = mapLayer
        let currentDark = darkMap

        OSMTileLoader.shared.fetch(layer: currentLayer, dark: currentDark, z: z, x: x, y: y) { [weak self, weak imageView] image in
            guard let self else { return }
            self.inFlight.remove(flightKey)
            guard let image, let imageView,
                  imageView.superview === self.tileView,
                  self.mapLayer == currentLayer,
                  self.darkMap == currentDark else { return }
            imageView.image = image
            imageView.tag = 2
        }
    }

    private func redrawOverlays() {
        // Route polyline (white casing + Google/Web blue line)
        if routeCoordinates.count >= 2 {
            let path = UIBezierPath()
            for (idx, coord) in routeCoordinates.enumerated() {
                let pt = pointOnView(for: coord)
                if idx == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
            }
            routeCasingLayer.path = path.cgPath
            routeLayer.path = path.cgPath
        } else {
            routeCasingLayer.path = nil
            routeLayer.path = nil
        }

        // Measure distance dashed line + vertex dots
        if !measureCoordinates.isEmpty {
            let linePath = UIBezierPath()
            let dotsPath = UIBezierPath()
            for (idx, coord) in measureCoordinates.enumerated() {
                let pt = pointOnView(for: coord)
                if idx == 0 { linePath.move(to: pt) } else { linePath.addLine(to: pt) }
                dotsPath.append(UIBezierPath(ovalIn: CGRect(x: pt.x - 5, y: pt.y - 5, width: 10, height: 10)))
            }
            measureLineLayer.path = measureCoordinates.count >= 2 ? linePath.cgPath : nil
            measureDotsLayer.path = dotsPath.cgPath
        } else {
            measureLineLayer.path = nil
            measureDotsLayer.path = nil
        }

        // Pulsing user location dot + accuracy circle
        if let loc = userLocation, CLLocationCoordinate2DIsValid(loc.coordinate) {
            let pt = pointOnView(for: loc.coordinate)
            let metersPerPixel = 156543.03392 * cos(loc.coordinate.latitude * .pi / 180.0) / pow(2.0, exactZoom)
            let accRadius = CGFloat(min(max(loc.horizontalAccuracy, 15.0), 400.0) / max(metersPerPixel, 0.05))
            userAccRing.isHidden = false
            userAccRing.frame = CGRect(x: pt.x - accRadius, y: pt.y - accRadius, width: accRadius * 2, height: accRadius * 2)
            userAccRing.layer.cornerRadius = accRadius

            userPulseRing.isHidden = false
            userPulseRing.center = pt
            if userPulseRing.layer.animation(forKey: "locPulse") == nil {
                let scale = CABasicAnimation(keyPath: "transform.scale")
                scale.fromValue = 0.7
                scale.toValue = 2.1
                let opacity = CABasicAnimation(keyPath: "opacity")
                opacity.fromValue = 0.85
                opacity.toValue = 0.0
                let group = CAAnimationGroup()
                group.animations = [scale, opacity]
                group.duration = 2.0
                group.repeatCount = .infinity
                group.timingFunction = CAMediaTimingFunction(name: .easeOut)
                userPulseRing.layer.add(group, forKey: "locPulse")
            }

            userDot.isHidden = false
            userDot.center = pt
        } else {
            userAccRing.isHidden = true
            userPulseRing.isHidden = true
            userDot.isHidden = true
        }

        // Dropped pin
        if let pin = droppedPin {
            droppedPinView.isHidden = false
            droppedPinView.center = pointOnView(for: pin)
        } else {
            droppedPinView.isHidden = true
        }
    }

    private func redrawMarkers(force: Bool) {
        let visibleBounds = currentBounds()
        let showLabels = exactZoom >= 14.0

        // Merge places + community places (community takes precedence for same id)
        var byId: [String: Place] = [:]
        var ordered: [Place] = []
        for p in places {
            if byId[p.id] == nil {
                byId[p.id] = p
                ordered.append(p)
            }
        }
        for cp in communityPlaces {
            if byId[cp.id] == nil {
                ordered.append(cp)
            }
            byId[cp.id] = cp
        }

        let inView = ordered.compactMap { byId[$0.id] }
            .filter { visibleBounds.contains($0.coordinate, pad: 0.12) }
            .prefix(200)

        let sig = "\(showLabels ? "L" : "D"):\(selectedPlaceId ?? ""):\(inView.map(\.id).joined(separator: ","))"
        if !force && sig == lastMarkerSignature {
            // Fast reposition only
            for sub in markerView.subviews {
                if let btn = sub as? UIButton, let p = placeByButtonTag[btn.tag] {
                    btn.center = pointOnView(for: p.coordinate)
                } else if let lbl = sub as? UILabel, let p = placeByButtonTag[lbl.tag - 100_000] {
                    let pt = pointOnView(for: p.coordinate)
                    lbl.frame.origin = CGPoint(x: pt.x + 11, y: pt.y - lbl.bounds.height / 2.0)
                }
            }
            return
        }

        lastMarkerSignature = sig
        for sub in markerView.subviews { sub.removeFromSuperview() }
        placeByButtonTag.removeAll()

        var labelCount = 0
        for (idx, place) in inView.enumerated() {
            let tag = idx + 1
            placeByButtonTag[tag] = place
            let pt = pointOnView(for: place.coordinate)
            let isSelected = (place.id == selectedPlaceId)
            let isComm = place.isCommunity

            let dotSize: CGFloat = isSelected ? 20 : (isComm ? 14 : 15)
            let btn = UIButton(type: .custom)
            btn.tag = tag
            btn.bounds = CGRect(x: 0, y: 0, width: 32, height: 32)
            btn.center = pt
            btn.addTarget(self, action: #selector(handleMarkerTap(_:)), for: .touchUpInside)

            let dot = UIView(frame: CGRect(
                x: (32 - dotSize) / 2,
                y: (32 - dotSize) / 2,
                width: dotSize,
                height: dotSize
            ))
            dot.isUserInteractionEnabled = false
            dot.backgroundColor = isComm ? UIColor(hex: 0x16a34a) : CategoryStyle.uiColor(for: place.categoryGroup ?? place.category)
            dot.layer.cornerRadius = dotSize / 2
            dot.layer.borderWidth = isSelected ? 3.0 : 2.5
            dot.layer.borderColor = UIColor.white.cgColor
            dot.layer.shadowColor = UIColor.black.cgColor
            dot.layer.shadowOpacity = isSelected ? 0.5 : 0.35
            dot.layer.shadowRadius = isSelected ? 5 : 3
            dot.layer.shadowOffset = CGSize(width: 0, height: 1)
            btn.addSubview(dot)

            if isSelected {
                let halo = UIView(frame: CGRect(x: 2, y: 2, width: 28, height: 28))
                halo.isUserInteractionEnabled = false
                halo.backgroundColor = UIColor(hex: 0x0a5cd1).withAlphaComponent(0.22)
                halo.layer.cornerRadius = 14
                btn.insertSubview(halo, belowSubview: dot)
            }

            markerView.addSubview(btn)

            if (showLabels && labelCount < 24) || isSelected {
                labelCount += 1
                let lbl = PaddingLabel()
                lbl.tag = 100_000 + tag
                lbl.text = place.name
                lbl.font = .systemFont(ofSize: 11, weight: .semibold)
                lbl.textColor = UIColor(hex: 0x151a20)
                lbl.backgroundColor = UIColor.white.withAlphaComponent(0.95)
                lbl.layer.cornerRadius = 5
                lbl.layer.masksToBounds = false
                lbl.layer.shadowColor = UIColor.black.cgColor
                lbl.layer.shadowOpacity = 0.18
                lbl.layer.shadowRadius = 3
                lbl.layer.shadowOffset = CGSize(width: 0, height: 1)
                lbl.isUserInteractionEnabled = false
                lbl.sizeToFit()
                let cappedW = min(lbl.bounds.width, 150)
                lbl.frame = CGRect(
                    x: pt.x + 11,
                    y: pt.y - lbl.bounds.height / 2.0,
                    width: cappedW,
                    height: lbl.bounds.height
                )
                markerView.addSubview(lbl)
            }
        }
    }

    // MARK: Gesture Handlers

    @objc private func handlePan(_ g: UIPanGestureRecognizer) {
        let t = g.translation(in: self)
        switch g.state {
        case .began:
            canvas.layer.removeAllAnimations()
            canvas.transform = .identity
            panOrigin = project(centerCoordinate, zoom: exactZoom)
        case .changed:
            let n = pow(2.0, exactZoom)
            let cx = Double(panOrigin.x - t.x)
            let cy = Double(panOrigin.y - t.y)
            let lon = wrapLongitude(cx / (Double(tileSize) * n) * 360.0 - 180.0)
            let merc = .pi * (1.0 - 2.0 * cy / (Double(tileSize) * n))
            let lat = max(-85.0, min(85.0, atan(sinh(merc)) * 180.0 / .pi))
            centerCoordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
            redraw(rebuildMarkers: false)
        case .ended, .cancelled:
            let vel = g.velocity(in: self)
            let speed = hypot(vel.x, vel.y)
            if speed > 160 {
                let dx = max(-220, min(220, vel.x * 0.14))
                let dy = max(-220, min(220, vel.y * 0.14))
                let curPx = project(centerCoordinate, zoom: exactZoom)
                let n = pow(2.0, exactZoom)
                let targetX = Double(curPx.x - dx)
                let targetY = Double(curPx.y - dy)
                let lon = wrapLongitude(targetX / (Double(tileSize) * n) * 360.0 - 180.0)
                let merc = .pi * (1.0 - 2.0 * targetY / (Double(tileSize) * n))
                let lat = max(-85.0, min(85.0, atan(sinh(merc)) * 180.0 / .pi))
                UIView.animate(
                    withDuration: 0.25,
                    delay: 0,
                    options: [.curveEaseOut, .allowUserInteraction],
                    animations: {
                        self.canvas.transform = CGAffineTransform(translationX: dx, y: dy)
                    },
                    completion: { _ in
                        self.canvas.transform = .identity
                        self.centerCoordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
                        self.redraw(rebuildMarkers: true)
                        self.emitCameraIdle()
                    }
                )
            } else {
                redraw(rebuildMarkers: true)
                emitCameraIdle()
            }
        default:
            break
        }
    }

    @objc private func handlePinch(_ g: UIPinchGestureRecognizer) {
        let loc = g.location(in: self)
        let mid = CGPoint(x: bounds.width / 2.0, y: bounds.height / 2.0)

        switch g.state {
        case .began:
            canvas.layer.removeAllAnimations()
            canvas.transform = .identity
            pinchFocal = loc
            pinchAnchorCoord = coordinate(for: loc)
            pinchStartZoom = exactZoom
        case .changed:
            let rawScale = max(0.15, min(6.0, Double(g.scale)))
            let clampedZoom = min(maxZoom, max(minZoom, pinchStartZoom + log2(rawScale)))
            let s = CGFloat(pow(2.0, clampedZoom - pinchStartZoom))
            let dx = (loc.x - mid.x) - s * (pinchFocal.x - mid.x)
            let dy = (loc.y - mid.y) - s * (pinchFocal.y - mid.y)
            canvas.transform = CGAffineTransform(translationX: dx, y: dy).scaledBy(x: s, y: s)
        case .ended, .cancelled:
            let rawScale = max(0.15, min(6.0, Double(g.scale)))
            let nextZoom = min(maxZoom, max(minZoom, pinchStartZoom + log2(rawScale)))
            canvas.transform = .identity
            exactZoom = nextZoom
            let anchorPx = project(pinchAnchorCoord, zoom: nextZoom)
            let n = pow(2.0, nextZoom)
            let cx = Double(anchorPx.x - (loc.x - mid.x))
            let cy = Double(anchorPx.y - (loc.y - mid.y))
            let lon = wrapLongitude(cx / (Double(tileSize) * n) * 360.0 - 180.0)
            let merc = .pi * (1.0 - 2.0 * cy / (Double(tileSize) * n))
            let lat = max(-85.0, min(85.0, atan(sinh(merc)) * 180.0 / .pi))
            centerCoordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
            redraw(rebuildMarkers: true)
            emitCameraIdle()
        default:
            break
        }
    }

    @objc private func handleDoubleTap(_ g: UITapGestureRecognizer) {
        let pt = g.location(in: self)
        let mid = CGPoint(x: bounds.width / 2.0, y: bounds.height / 2.0)
        let nextZoom = min(maxZoom, exactZoom + 1.0)
        guard nextZoom > exactZoom + 0.01 else { return }
        let anchor = coordinate(for: pt)
        let s = CGFloat(pow(2.0, nextZoom - exactZoom))
        let tr = CGAffineTransform(translationX: pt.x - mid.x, y: pt.y - mid.y)
            .scaledBy(x: s, y: s)
            .translatedBy(x: -(pt.x - mid.x), y: -(pt.y - mid.y))

        canvas.layer.removeAllAnimations()
        UIView.animate(
            withDuration: 0.22,
            delay: 0,
            options: [.curveEaseOut, .allowUserInteraction],
            animations: { self.canvas.transform = tr },
            completion: { finished in
                guard finished else { return }
                self.canvas.transform = .identity
                self.exactZoom = nextZoom
                let anchorPx = self.project(anchor, zoom: nextZoom)
                let n = pow(2.0, nextZoom)
                let cx = Double(anchorPx.x - (pt.x - mid.x))
                let cy = Double(anchorPx.y - (pt.y - mid.y))
                let lon = self.wrapLongitude(cx / (Double(self.tileSize) * n) * 360.0 - 180.0)
                let merc = .pi * (1.0 - 2.0 * cy / (Double(self.tileSize) * n))
                let lat = max(-85.0, min(85.0, atan(sinh(merc)) * 180.0 / .pi))
                self.centerCoordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
                self.redraw(rebuildMarkers: true)
                self.emitCameraIdle()
            }
        )
    }

    @objc private func handleTwoFingerTap(_ g: UITapGestureRecognizer) {
        zoomBy(-1.0)
    }

    @objc private func handleSingleTap(_ g: UITapGestureRecognizer) {
        let pt = g.location(in: self)
        let hit = hitTest(pt, with: nil)
        if hit is UIButton { return }
        onMapTap?(coordinate(for: pt))
    }

    @objc private func handleLongPress(_ g: UILongPressGestureRecognizer) {
        guard g.state == .began else { return }
        let pt = g.location(in: self)
        let generator = UIImpactFeedbackGenerator(style: .medium)
        generator.impactOccurred()
        onMapLongPress?(coordinate(for: pt))
    }

    @objc private func handleMarkerTap(_ sender: UIButton) {
        guard let place = placeByButtonTag[sender.tag] else { return }
        let generator = UIImpactFeedbackGenerator(style: .light)
        generator.impactOccurred()
        onSelectPlace?(place)
    }

    @objc private func handleAttributionTap() {
        onAttributionTap?()
    }

    private func emitCameraIdle() {
        onCameraIdle?(centerCoordinate, exactZoom, currentBounds())
    }
}

private final class PaddingLabel: UILabel {
    private let inset = UIEdgeInsets(top: 2, left: 6, bottom: 2, right: 6)

    override func drawText(in rect: CGRect) {
        super.drawText(in: rect.inset(by: inset))
    }

    override var intrinsicContentSize: CGSize {
        let size = super.intrinsicContentSize
        return CGSize(width: size.width + inset.left + inset.right, height: size.height + inset.top + inset.bottom)
    }

    override func sizeThatFits(_ size: CGSize) -> CGSize {
        let fit = super.sizeThatFits(size)
        return CGSize(width: fit.width + inset.left + inset.right, height: fit.height + inset.top + inset.bottom)
    }
}
