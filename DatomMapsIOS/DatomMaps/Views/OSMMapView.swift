//
//  OSMMapView.swift
//  DatomMaps
//
//  High-performance pure-Swift OpenStreetMap tile & gesture engine (zero MapKit).
//  Designed for smooth 60/120fps navigation:
//  - Zero subview churn & zero offscreen shadow passes mid-gesture
//  - Pre-rendered bitmap marker sprites + incremental marker diffing
//  - CADisplayLink (60-120Hz) inertia deceleration & eased camera animations
//  - Simultaneous 2-finger pinch + pan via UIGestureRecognizerDelegate
//  - Two-layer pooled tile stack (underlay previous zoom + active zoom) with
//    TileSlot structs, fade-in, and background-cropped parent previews
//  - Diff-guarded SwiftUI updates so state refreshes never stall gestures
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

    // Updated only when camera motion settles (never per-frame during pan/pinch).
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

// MARK: - Marker Sprite Cache (pre-rendered bitmap dots — zero CALayer shadow passes)

private final class MarkerSpriteCache {
    static let shared = MarkerSpriteCache()
    private var sprites: [String: UIImage] = [:]

    func dotImage(hex: UInt32, selected: Bool, community: Bool) -> UIImage {
        let key = "\(hex)-\(selected ? 1 : 0)-\(community ? 1 : 0)"
        if let hit = sprites[key] { return hit }

        let canvasSize = CGSize(width: 34, height: 34)
        let renderer = UIGraphicsImageRenderer(size: canvasSize)
        let img = renderer.image { ctx in
            let cg = ctx.cgContext
            let center = CGPoint(x: canvasSize.width / 2, y: canvasSize.height / 2)

            if selected {
                cg.setFillColor(UIColor(hex: 0x0a5cd1).withAlphaComponent(0.24).cgColor)
                cg.fillEllipse(in: CGRect(x: center.x - 15, y: center.y - 15, width: 30, height: 30))
            }

            let dotSize: CGFloat = selected ? 19 : (community ? 14 : 15)
            let dotRect = CGRect(
                x: center.x - dotSize / 2,
                y: center.y - dotSize / 2,
                width: dotSize,
                height: dotSize
            )

            // Soft baked shadow
            cg.saveGState()
            cg.setShadow(
                offset: CGSize(width: 0, height: 1.5),
                blur: selected ? 4.5 : 3.0,
                color: UIColor.black.withAlphaComponent(selected ? 0.45 : 0.34).cgColor
            )
            cg.setFillColor(UIColor.white.cgColor)
            cg.fillEllipse(in: dotRect)
            cg.restoreGState()

            // Colored interior
            let border: CGFloat = selected ? 3.0 : 2.5
            let innerRect = dotRect.insetBy(dx: border, dy: border)
            let fillHex: UInt32 = community ? 0x16a34a : hex
            cg.setFillColor(UIColor(hex: fillHex).cgColor)
            cg.fillEllipse(in: innerRect)
        }
        sprites[key] = img
        return img
    }
}

// MARK: - Tile Slot Struct

private struct TileSlot {
    let z: Int
    let tx: Int
    let y: Int
    let view: UIImageView
}

// MARK: - Tile Store (Memory + Disk Cache + Background Decoding & Dark Filter)

private final class OSMTileLoader {
    static let shared = OSMTileLoader()

    let cache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.countLimit = 800
        return c
    }()

    let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.httpMaximumConnectionsPerHost = 8
        config.httpAdditionalHeaders = [
            "User-Agent": "DatomMaps/1.0 (iOS; OpenStreetMap)"
        ]
        config.requestCachePolicy = .returnCacheDataElseLoad
        config.urlCache = URLCache(
            memoryCapacity: 32 * 1024 * 1024,
            diskCapacity: 120 * 1024 * 1024,
            diskPath: "datom-osm-tiles"
        )
        return URLSession(configuration: config)
    }()

    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let decodeQueue = DispatchQueue(label: "com.datom.maps.osm.decode", qos: .userInitiated, attributes: .concurrent)

    func memoryCached(layer: OSMMapLayer, dark: Bool, z: Int, x: Int, y: Int) -> UIImage? {
        let applyDark = dark && layer != .satellite
        let key = "\(layer.rawValue)\(applyDark ? "-dark" : "")/\(z)/\(x)/\(y)" as NSString
        return cache.object(forKey: key)
    }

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

    func fetch(layer: OSMMapLayer, dark: Bool, z: Int, x: Int, y: Int, completion: @escaping (UIImage?, Bool) -> Void) {
        let applyDark = dark && layer != .satellite
        let key = "\(layer.rawValue)\(applyDark ? "-dark" : "")/\(z)/\(x)/\(y)" as NSString
        if let hit = cache.object(forKey: key) {
            completion(hit, true)
            return
        }
        let rawKey = "\(layer.rawValue)/\(z)/\(x)/\(y)" as NSString
        if applyDark, let rawHit = cache.object(forKey: rawKey) {
            decodeQueue.async {
                let styled = self.darkStyle(image: rawHit)
                self.cache.setObject(styled, forKey: key)
                DispatchQueue.main.async { completion(styled, true) }
            }
            return
        }

        guard let url = layer.tileURL(z: z, x: x, y: y) else {
            completion(nil, false)
            return
        }

        var req = URLRequest(url: url)
        req.setValue("DatomMaps/1.0 (iOS; OpenStreetMap)", forHTTPHeaderField: "User-Agent")

        session.dataTask(with: req) { data, response, error in
            let status = (response as? HTTPURLResponse)?.statusCode ?? 200
            guard error == nil, status == 200, let data, !data.isEmpty,
                  let decoded = UIImage(data: data) else {
                DispatchQueue.main.async { completion(nil, false) }
                return
            }
            self.decodeQueue.async {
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
                DispatchQueue.main.async { completion(output, false) }
            }
        }.resume()
    }

    func cachedParentPreview(layer: OSMMapLayer, dark: Bool, z: Int, x: Int, y: Int, completion: @escaping (UIImage?) -> Void) {
        guard z > 2 else { completion(nil); return }
        let applyDark = dark && layer != .satellite
        // Walk up to 2 ancestor zoom levels to find any cached tile for instant preview.
        for shift in 1...2 {
            let pz = z - shift
            guard pz >= 2 else { break }
            let px = x >> shift
            let py = y >> shift
            let pKey = "\(layer.rawValue)\(applyDark ? "-dark" : "")/\(pz)/\(px)/\(py)" as NSString
            if let parent = cache.object(forKey: pKey), let cg = parent.cgImage {
                let scale = 1 << shift
                let subX = x & (scale - 1)
                let subY = y & (scale - 1)
                decodeQueue.async {
                    let pw = CGFloat(cg.width) / CGFloat(scale)
                    let ph = CGFloat(cg.height) / CGFloat(scale)
                    let cropRect = CGRect(x: CGFloat(subX) * pw, y: CGFloat(subY) * ph, width: pw, height: ph)
                    let cropped = cg.cropping(to: cropRect).map { UIImage(cgImage: $0) }
                    DispatchQueue.main.async { completion(cropped) }
                }
                return
            }
        }
        completion(nil)
    }
}

// MARK: - Camera Animation State

private struct CameraAnimation {
    let startCenter: CGPoint     // world px at zoom 0 (0..256)
    let targetCenter: CGPoint    // world px at zoom 0 (0..256)
    let startZoom: Double
    let targetZoom: Double
    let startTime: CFTimeInterval
    let duration: CFTimeInterval
}

// MARK: - OSMMapUIView (60/120fps OpenStreetMap Canvas)

final class OSMMapUIView: UIView, UIGestureRecognizerDelegate {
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

    // Inputs
    private var places: [Place] = []
    private var communityPlaces: [Place] = []
    private var selectedPlaceId: String?
    private var userLocation: CLLocation?
    private var routeCoordinates: [CLLocationCoordinate2D] = []
    private var measureCoordinates: [CLLocationCoordinate2D] = []
    private var droppedPin: CLLocationCoordinate2D?

    // View hierarchy:
    //   tileStage
    //     ├── underlayTileView (previous zoom tiles kept alive until new zoom fills)
    //     └── tileView (active zoom tiles)
    //   overlayView (route, measure, GPS dot, dropped pin)
    //   markerView (unscaled crisp marker buttons + labels)
    private let tileStage = UIView()
    private let underlayTileView = UIView()
    private let tileView = UIView()
    private let overlayView = UIView()
    private let markerView = UIView()

    // Tile state (TileSlot structs avoid per-frame string splitting)
    private var currentTileZ: Int = -1
    private var underlayTileZ: Int = -1
    private var tiles: [String: TileSlot] = [:]
    private var underlayTiles: [String: TileSlot] = [:]
    private var tilePool: [UIImageView] = []
    private var inFlight: Set<String> = []

    // Marker pool & diff state
    private var markerButtons: [String: UIButton] = [:]
    private var markerLabels: [String: PaddingLabel] = [:]
    private var markerPlaces: [String: Place] = [:]
    private var markerCoords: [String: CLLocationCoordinate2D] = [:]
    private var markerIdByTag: [Int: String] = [:]
    private var nextMarkerTag: Int = 1

    // Overlays
    private let routeCasingLayer = CAShapeLayer()
    private let routeLayer = CAShapeLayer()
    private let measureLineLayer = CAShapeLayer()
    private let measureDotsLayer = CAShapeLayer()
    private let userAccRing = UIView()
    private let userPulseRing = UIView()
    private let userDot = UIView()
    private let droppedPinView = UIView()
    private let attributionButton = UIButton(type: .system)

    // Gesture & physics state
    private var panGesture: UIPanGestureRecognizer!
    private var pinchGesture: UIPinchGestureRecognizer!
    private var isPanning = false
    private var isPinching = false
    private var panAnchorWorldPx: CGPoint = .zero
    private var panAnchorTranslation: CGPoint = .zero
    private var pinchStartZoom: Double = 14.5
    private var pinchAnchorCoord = CLLocationCoordinate2D(latitude: 0, longitude: 0)

    // CADisplayLink for 60/120fps inertia & eased zoom/flyTo
    private var displayLink: CADisplayLink?
    private var lastFrameTime: CFTimeInterval = 0
    private var velocity: CGPoint = .zero
    private var cameraAnimation: CameraAnimation?

    private var lastLayoutSize: CGSize = .zero
    private var didEmitInitialCamera = false
    private var needsMarkerReconcile = false

    private var isInteracting: Bool {
        isPanning || isPinching || cameraAnimation != nil || hypot(velocity.x, velocity.y) > 8.0
    }

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        setup()
    }

    deinit {
        displayLink?.invalidate()
    }

    private func setup() {
        clipsToBounds = true
        backgroundColor = UIColor(hex: 0xe8ecef)
        isMultipleTouchEnabled = true

        tileStage.clipsToBounds = false
        tileStage.isUserInteractionEnabled = false
        addSubview(tileStage)

        underlayTileView.clipsToBounds = false
        underlayTileView.isUserInteractionEnabled = false
        tileStage.addSubview(underlayTileView)

        tileView.clipsToBounds = false
        tileView.isUserInteractionEnabled = false
        tileStage.addSubview(tileView)

        overlayView.clipsToBounds = false
        overlayView.isUserInteractionEnabled = false
        addSubview(overlayView)

        markerView.clipsToBounds = false
        addSubview(markerView)

        // Route & measure vector layers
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

        // Pulsing blue GPS dot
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
        userDot.isHidden = true
        overlayView.addSubview(userDot)

        // Dropped pin
        droppedPinView.bounds = CGRect(x: 0, y: 0, width: 26, height: 26)
        droppedPinView.backgroundColor = UIColor(hex: 0x0a5cd1)
        droppedPinView.layer.cornerRadius = 13
        droppedPinView.layer.borderWidth = 3
        droppedPinView.layer.borderColor = UIColor.white.cgColor
        let inner = UIView(frame: CGRect(x: 9, y: 9, width: 8, height: 8))
        inner.backgroundColor = .white
        inner.layer.cornerRadius = 4
        droppedPinView.addSubview(inner)
        droppedPinView.isHidden = true
        overlayView.addSubview(droppedPinView)

        // Attribution pill
        attributionButton.setTitle("© datom.maps · OSM", for: .normal)
        attributionButton.titleLabel?.font = .systemFont(ofSize: 10.5, weight: .semibold)
        attributionButton.setTitleColor(UIColor(hex: 0x5f6b78), for: .normal)
        attributionButton.backgroundColor = UIColor.white.withAlphaComponent(0.86)
        attributionButton.layer.cornerRadius = 6
        attributionButton.contentEdgeInsets = UIEdgeInsets(top: 3, left: 8, bottom: 3, right: 8)
        attributionButton.addTarget(self, action: #selector(handleAttributionTap), for: .touchUpInside)
        addSubview(attributionButton)

        // Gestures — pan + pinch work simultaneously
        panGesture = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        panGesture.minimumNumberOfTouches = 1
        panGesture.maximumNumberOfTouches = 2
        panGesture.delegate = self
        addGestureRecognizer(panGesture)

        pinchGesture = UIPinchGestureRecognizer(target: self, action: #selector(handlePinch(_:)))
        pinchGesture.delegate = self
        addGestureRecognizer(pinchGesture)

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

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        (gestureRecognizer === panGesture && otherGestureRecognizer === pinchGesture) ||
        (gestureRecognizer === pinchGesture && otherGestureRecognizer === panGesture)
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        // Arrest inertia/animation cleanly on finger down (zero snap-back)
        stopPhysicsAndAnimation()
        super.touchesBegan(touches, with: event)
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

        if bounds.size != lastLayoutSize && bounds.width > 0 && bounds.height > 0 {
            lastLayoutSize = bounds.size
            tileStage.transform = .identity
            tileStage.frame = bounds
            underlayTileView.transform = .identity
            underlayTileView.frame = bounds
            tileView.transform = .identity
            tileView.frame = bounds
            overlayView.frame = bounds
            markerView.frame = bounds
            renderFrame(reconcileMarkers: true)
            if !didEmitInitialCamera {
                didEmitInitialCamera = true
                emitCameraIdle()
            }
        }
    }

    // MARK: Diff-Guarded State Updates from SwiftUI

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
        let locChanged = !sameCoordinate(self.userLocation?.coordinate, userLocation?.coordinate)
        let routeChanged = !sameCoordinateArray(self.routeCoordinates, routeCoordinates)
        let measureChanged = !sameCoordinateArray(self.measureCoordinates, measureCoordinates)
        let pinChanged = !sameCoordinate(self.droppedPin, droppedPin)

        guard layerChanged || markersChanged || locChanged || routeChanged || measureChanged || pinChanged else {
            return
        }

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
            clearAllTiles()
            layoutTiles()
        }
        if locChanged || routeChanged || measureChanged || pinChanged {
            redrawOverlays()
        }
        if markersChanged {
            if isInteracting {
                needsMarkerReconcile = true
            } else {
                reconcileMarkers()
            }
        }
    }

    private func sameCoordinate(_ a: CLLocationCoordinate2D?, _ b: CLLocationCoordinate2D?) -> Bool {
        switch (a, b) {
        case (nil, nil): return true
        case let (lhs?, rhs?):
            return abs(lhs.latitude - rhs.latitude) < 1e-6 && abs(lhs.longitude - rhs.longitude) < 1e-6
        default: return false
        }
    }

    private func sameCoordinateArray(_ a: [CLLocationCoordinate2D], _ b: [CLLocationCoordinate2D]) -> Bool {
        guard a.count == b.count else { return false }
        if a.isEmpty { return true }
        return sameCoordinate(a.first, b.first) && sameCoordinate(a.last, b.last)
    }

    // MARK: Smooth Camera API (60/120fps CADisplayLink Easing)

    func flyTo(coordinate: CLLocationCoordinate2D, zoom targetZoom: Double) {
        let clampedZoom = min(maxZoom, max(minZoom, targetZoom))
        let clampedCoord = CLLocationCoordinate2D(
            latitude: max(-85.0, min(85.0, coordinate.latitude)),
            longitude: wrapLongitude(coordinate.longitude)
        )
        animateCamera(to: clampedCoord, zoom: clampedZoom, duration: 0.28)
    }

    func zoomBy(_ delta: Double) {
        let nextZoom = min(maxZoom, max(minZoom, exactZoom.rounded() + delta))
        guard abs(nextZoom - exactZoom) >= 0.05 else { return }
        animateCamera(to: centerCoordinate, zoom: nextZoom, duration: 0.22)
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
        let target = CLLocationCoordinate2D(latitude: (minLat + maxLat) / 2.0, longitude: (minLon + maxLon) / 2.0)
        let w = max(bounds.width - 80, 120)
        let h = max(bounds.height - 180, 120)
        let lonFrac = max((maxLon - minLon) / 360.0, 0.0005)
        let latFrac = max((mercatorY(maxLat) - mercatorY(minLat)).magnitude, 0.0005)
        let zoomX = log2(Double(w) / (Double(tileSize) * lonFrac))
        let zoomY = log2(Double(h) / (Double(tileSize) * latFrac))
        let targetZoom = min(cap, max(minZoom, min(zoomX, zoomY)))
        animateCamera(to: target, zoom: targetZoom, duration: 0.30)
    }

    private func animateCamera(to coordinate: CLLocationCoordinate2D, zoom targetZoom: Double, duration: CFTimeInterval) {
        stopPhysicsAndAnimation()
        let startUnit = project(centerCoordinate, zoom: 0)
        let endUnit = project(coordinate, zoom: 0)
        cameraAnimation = CameraAnimation(
            startCenter: startUnit,
            targetCenter: endUnit,
            startZoom: exactZoom,
            targetZoom: targetZoom,
            startTime: CACurrentMediaTime(),
            duration: duration
        )
        startDisplayLink()
    }

    // MARK: CADisplayLink Driver (Inertia + Eased Camera Animations)

    private func startDisplayLink() {
        if displayLink != nil { return }
        lastFrameTime = CACurrentMediaTime()
        let link = CADisplayLink(target: self, selector: #selector(handleDisplayLink(_:)))
        if #available(iOS 15.0, *) {
            link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        }
        link.add(to: .main, forMode: .common)
        displayLink = link
    }

    private func stopPhysicsAndAnimation() {
        velocity = .zero
        cameraAnimation = nil
        displayLink?.invalidate()
        displayLink = nil
    }

    @objc private func handleDisplayLink(_ link: CADisplayLink) {
        let now = CACurrentMediaTime()
        let dt = min(0.05, max(0.001, now - lastFrameTime))
        lastFrameTime = now

        if let anim = cameraAnimation {
            let t = min(1.0, (now - anim.startTime) / max(anim.duration, 0.01))
            let eased = 1.0 - pow(1.0 - t, 3.0)
            let ux = anim.startCenter.x + (anim.targetCenter.x - anim.startCenter.x) * CGFloat(eased)
            let uy = anim.startCenter.y + (anim.targetCenter.y - anim.startCenter.y) * CGFloat(eased)
            exactZoom = anim.startZoom + (anim.targetZoom - anim.startZoom) * eased
            centerCoordinate = coordinate(fromWorldPx: CGPoint(x: ux, y: uy), zoom: 0)
            renderFrame(reconcileMarkers: false)

            if t >= 1.0 {
                cameraAnimation = nil
                stopPhysicsAndAnimation()
                reconcileMarkers()
                emitCameraIdle()
            }
            return
        }

        let speed = hypot(velocity.x, velocity.y)
        if speed > 12.0 {
            let dx = velocity.x * CGFloat(dt)
            let dy = velocity.y * CGFloat(dt)
            let curPx = project(centerCoordinate, zoom: exactZoom)
            centerCoordinate = coordinate(fromWorldPx: CGPoint(x: curPx.x - dx, y: curPx.y - dy), zoom: exactZoom)
            let decay = CGFloat(pow(0.0025, dt))
            velocity.x *= decay
            velocity.y *= decay
            renderFrame(reconcileMarkers: false)
        } else {
            stopPhysicsAndAnimation()
            reconcileMarkers()
            emitCameraIdle()
        }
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

    private func coordinate(fromWorldPx px: CGPoint, zoom z: Double) -> CLLocationCoordinate2D {
        let n = pow(2.0, z)
        let lon = wrapLongitude(Double(px.x) / (Double(tileSize) * n) * 360.0 - 180.0)
        let merc = .pi * (1.0 - 2.0 * Double(px.y) / (Double(tileSize) * n))
        let lat = max(-85.0, min(85.0, atan(sinh(merc)) * 180.0 / .pi))
        return CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    private func pointOnView(for coord: CLLocationCoordinate2D, centerPx: CGPoint? = nil) -> CGPoint {
        let cPx = centerPx ?? project(centerCoordinate, zoom: exactZoom)
        let ptPx = project(coord, zoom: exactZoom)
        return CGPoint(
            x: ptPx.x - cPx.x + bounds.width / 2.0,
            y: ptPx.y - cPx.y + bounds.height / 2.0
        )
    }

    private func coordinate(forViewPoint point: CGPoint) -> CLLocationCoordinate2D {
        let centerPx = project(centerCoordinate, zoom: exactZoom)
        let wx = centerPx.x + (point.x - bounds.width / 2.0)
        let wy = centerPx.y + (point.y - bounds.height / 2.0)
        return coordinate(fromWorldPx: CGPoint(x: wx, y: wy), zoom: exactZoom)
    }

    private func currentBounds() -> OSMMapBounds {
        let nw = coordinate(forViewPoint: CGPoint(x: 0, y: 0))
        let se = coordinate(forViewPoint: CGPoint(x: bounds.width, y: bounds.height))
        return OSMMapBounds(south: se.latitude, west: nw.longitude, north: nw.latitude, east: se.longitude)
    }

    private func wrapLongitude(_ lon: Double) -> Double {
        var v = lon
        while v > 180.0 { v -= 360.0 }
        while v < -180.0 { v += 360.0 }
        return v
    }

    // MARK: Fast Frame Render (Safe to run at 120Hz)

    private func renderFrame(reconcileMarkers shouldReconcile: Bool) {
        guard bounds.width > 1, bounds.height > 1 else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layoutTiles()
        redrawOverlays()
        repositionExistingMarkers()
        CATransaction.commit()

        if shouldReconcile || needsMarkerReconcile {
            if !isInteracting {
                needsMarkerReconcile = false
                reconcileMarkers()
            }
        }
    }

    // MARK: Two-Layer Tile Engine (Underlay Previous Zoom + Active Zoom)

    private func dequeueTileView() -> UIImageView {
        if let reused = tilePool.popLast() {
            reused.image = nil
            reused.alpha = 1.0
            reused.tag = 0
            return reused
        }
        let iv = UIImageView(frame: .zero)
        iv.contentMode = .scaleToFill
        iv.isOpaque = true
        return iv
    }

    private func recycleTileView(_ iv: UIImageView) {
        iv.removeFromSuperview()
        iv.image = nil
        iv.tag = 0
        if tilePool.count < 80 {
            tilePool.append(iv)
        }
    }

    private func clearAllTiles() {
        for slot in tiles.values { recycleTileView(slot.view) }
        tiles.removeAll()
        for slot in underlayTiles.values { recycleTileView(slot.view) }
        underlayTiles.removeAll()
        inFlight.removeAll()
        currentTileZ = -1
        underlayTileZ = -1
    }

    private func layoutTiles() {
        let tileZ = Int(min(maxZoom, max(minZoom, exactZoom.rounded())))

        // When integer zoom changes, demote loaded active tiles to underlay
        // so zooming never flashes blank gray while new tiles load.
        if currentTileZ != -1 && currentTileZ != tileZ {
            for slot in underlayTiles.values { recycleTileView(slot.view) }
            underlayTiles.removeAll()
            underlayTileZ = currentTileZ
            for (k, slot) in tiles {
                if slot.view.image != nil {
                    underlayTileView.addSubview(slot.view)
                    underlayTiles[k] = slot
                } else {
                    recycleTileView(slot.view)
                }
            }
            tiles.removeAll()
        }
        currentTileZ = tileZ

        // Position underlay tiles using TileSlot ints (no string splitting)
        if underlayTileZ != -1 && !underlayTiles.isEmpty {
            let uScale = CGFloat(pow(2.0, exactZoom - Double(underlayTileZ)))
            let uCenter = project(centerCoordinate, zoom: Double(underlayTileZ))
            underlayTileView.transform = .identity
            underlayTileView.frame = bounds
            let uN = 1 << underlayTileZ
            let baseTileX = Int(floor(uCenter.x / tileSize))
            for slot in underlayTiles.values {
                let wrapShift = Int(round(Double(baseTileX - slot.tx) / Double(uN))) * uN
                let x = slot.tx + wrapShift
                slot.view.frame = CGRect(
                    x: CGFloat(x) * tileSize - uCenter.x + bounds.width / 2.0,
                    y: CGFloat(slot.y) * tileSize - uCenter.y + bounds.height / 2.0,
                    width: tileSize + 0.5,
                    height: tileSize + 0.5
                )
            }
            underlayTileView.transform = CGAffineTransform(scaleX: uScale, y: uScale)
        }

        // Layout active zoom tiles with a 1-tile prefetch margin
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
        var allVisibleLoaded = true

        if minX <= maxX && minY <= maxY {
            for x in minX...maxX {
                for y in minY...maxY {
                    let tx = ((x % n) + n) % n
                    let key = "\(tileZ)/\(tx)/\(y)"
                    keep.insert(key)

                    let iv: UIImageView
                    if let existing = tiles[key] {
                        iv = existing.view
                    } else {
                        let fresh = dequeueTileView()
                        fresh.backgroundColor = .clear
                        tileView.addSubview(fresh)
                        tiles[key] = TileSlot(z: tileZ, tx: tx, y: y, view: fresh)
                        iv = fresh
                    }

                    iv.frame = CGRect(
                        x: CGFloat(x) * tileSize - tileCenter.x + bounds.width / 2.0,
                        y: CGFloat(y) * tileSize - tileCenter.y + bounds.height / 2.0,
                        width: tileSize + 0.5,
                        height: tileSize + 0.5
                    )

                    if iv.tag != 2 {
                        allVisibleLoaded = false
                        requestTile(z: tileZ, x: tx, y: y, key: key, imageView: iv)
                    }
                }
            }
        }

        for (key, slot) in tiles where !keep.contains(key) {
            recycleTileView(slot.view)
            tiles.removeValue(forKey: key)
        }

        if abs(fracScale - 1.0) > 0.0005 {
            tileView.transform = CGAffineTransform(scaleX: fracScale, y: fracScale)
        }

        if allVisibleLoaded && !underlayTiles.isEmpty {
            for slot in underlayTiles.values { recycleTileView(slot.view) }
            underlayTiles.removeAll()
            underlayTileZ = -1
        }
    }

    private func requestTile(z: Int, x: Int, y: Int, key: String, imageView: UIImageView) {
        if imageView.tag == 2 && imageView.image != nil { return }

        // Instant synchronous memory-cache hit
        if let hit = OSMTileLoader.shared.memoryCached(layer: mapLayer, dark: darkMap, z: z, x: x, y: y) {
            imageView.image = hit
            imageView.alpha = 1.0
            imageView.tag = 2
            return
        }

        let currentLayer = mapLayer
        let currentDark = darkMap

        // Background-cropped parent preview if underlay isn't covering it
        if imageView.image == nil && underlayTiles.isEmpty {
            OSMTileLoader.shared.cachedParentPreview(layer: currentLayer, dark: currentDark, z: z, x: x, y: y) { [weak self, weak imageView] preview in
                guard let self, let preview, let imageView,
                      imageView.tag != 2,
                      imageView.superview === self.tileView,
                      self.mapLayer == currentLayer,
                      self.darkMap == currentDark else { return }
                imageView.image = preview
                imageView.tag = 1
            }
        }

        let flightKey = "\(currentLayer.rawValue)-\(currentDark ? 1 : 0)/\(key)"
        guard !inFlight.contains(flightKey) else { return }
        inFlight.insert(flightKey)

        OSMTileLoader.shared.fetch(layer: currentLayer, dark: currentDark, z: z, x: x, y: y) { [weak self, weak imageView] image, fromCache in
            guard let self else { return }
            self.inFlight.remove(flightKey)
            guard let image, let imageView,
                  imageView.superview === self.tileView,
                  self.mapLayer == currentLayer,
                  self.darkMap == currentDark else { return }

            imageView.tag = 2
            if fromCache || imageView.image != nil {
                imageView.image = image
                imageView.alpha = 1.0
            } else {
                imageView.alpha = 0.0
                imageView.image = image
                UIView.animate(withDuration: 0.12, delay: 0, options: [.allowUserInteraction]) {
                    imageView.alpha = 1.0
                }
            }
        }
    }

    // MARK: Fast Overlays & Marker Positioning

    private func redrawOverlays() {
        let centerPx = project(centerCoordinate, zoom: exactZoom)

        if routeCoordinates.count >= 2 {
            let path = UIBezierPath()
            for (idx, coord) in routeCoordinates.enumerated() {
                let pt = pointOnView(for: coord, centerPx: centerPx)
                if idx == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
            }
            routeCasingLayer.path = path.cgPath
            routeLayer.path = path.cgPath
        } else {
            routeCasingLayer.path = nil
            routeLayer.path = nil
        }

        if !measureCoordinates.isEmpty {
            let linePath = UIBezierPath()
            let dotsPath = UIBezierPath()
            for (idx, coord) in measureCoordinates.enumerated() {
                let pt = pointOnView(for: coord, centerPx: centerPx)
                if idx == 0 { linePath.move(to: pt) } else { linePath.addLine(to: pt) }
                dotsPath.append(UIBezierPath(ovalIn: CGRect(x: pt.x - 5, y: pt.y - 5, width: 10, height: 10)))
            }
            measureLineLayer.path = measureCoordinates.count >= 2 ? linePath.cgPath : nil
            measureDotsLayer.path = dotsPath.cgPath
        } else {
            measureLineLayer.path = nil
            measureDotsLayer.path = nil
        }

        if let loc = userLocation, CLLocationCoordinate2DIsValid(loc.coordinate) {
            let pt = pointOnView(for: loc.coordinate, centerPx: centerPx)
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

        if let pin = droppedPin {
            droppedPinView.isHidden = false
            droppedPinView.center = pointOnView(for: pin, centerPx: centerPx)
        } else {
            droppedPinView.isHidden = true
        }
    }

    /// O(activeMarkers) pure coordinate projection — zero allocations or subview churn.
    private func repositionExistingMarkers() {
        let centerPx = project(centerCoordinate, zoom: exactZoom)
        for (id, btn) in markerButtons {
            guard let coord = markerCoords[id] else { continue }
            let pt = pointOnView(for: coord, centerPx: centerPx)
            btn.center = pt
            if let lbl = markerLabels[id] {
                lbl.frame.origin = CGPoint(x: pt.x + 11, y: pt.y - lbl.bounds.height / 2.0)
            }
        }
    }

    /// Incremental marker reconciliation — runs only when camera settles or data changes.
    private func reconcileMarkers() {
        guard bounds.width > 1, bounds.height > 1 else { return }
        let visibleBounds = currentBounds()
        let showLabels = exactZoom >= 14.0
        let centerPx = project(centerCoordinate, zoom: exactZoom)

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

        let desiredList = ordered.compactMap { byId[$0.id] }
            .filter { visibleBounds.contains($0.coordinate, pad: 0.20) }
            .prefix(180)
        let desiredIds = Set(desiredList.map(\.id))

        for (id, btn) in markerButtons where !desiredIds.contains(id) {
            markerIdByTag.removeValue(forKey: btn.tag)
            btn.removeFromSuperview()
            markerButtons.removeValue(forKey: id)
            markerCoords.removeValue(forKey: id)
            markerPlaces.removeValue(forKey: id)
            if let lbl = markerLabels.removeValue(forKey: id) {
                lbl.removeFromSuperview()
            }
        }

        var labelCount = 0
        for place in desiredList {
            let id = place.id
            let pt = pointOnView(for: place.coordinate, centerPx: centerPx)
            let isSelected = (id == selectedPlaceId)
            let hex = CategoryStyle.hex(for: place.categoryGroup ?? place.category)
            let sprite = MarkerSpriteCache.shared.dotImage(hex: hex, selected: isSelected, community: place.isCommunity)

            markerPlaces[id] = place
            markerCoords[id] = place.coordinate

            let btn: UIButton
            if let existing = markerButtons[id] {
                btn = existing
            } else {
                let fresh = UIButton(type: .custom)
                let tag = nextMarkerTag
                nextMarkerTag += 1
                fresh.tag = tag
                fresh.bounds = CGRect(x: 0, y: 0, width: 34, height: 34)
                fresh.addTarget(self, action: #selector(handleMarkerTap(_:)), for: .touchUpInside)
                markerView.addSubview(fresh)
                markerButtons[id] = fresh
                markerIdByTag[tag] = id
                btn = fresh
            }
            btn.setImage(sprite, for: .normal)
            btn.center = pt
            if isSelected {
                markerView.bringSubviewToFront(btn)
            }

            let wantLabel = (showLabels && labelCount < 22) || isSelected
            if wantLabel {
                labelCount += 1
                let lbl: PaddingLabel
                if let existing = markerLabels[id] {
                    lbl = existing
                } else {
                    let fresh = PaddingLabel()
                    fresh.font = .systemFont(ofSize: 11, weight: .semibold)
                    fresh.textColor = UIColor(hex: 0x151a20)
                    fresh.backgroundColor = UIColor.white.withAlphaComponent(0.95)
                    fresh.layer.cornerRadius = 5
                    fresh.layer.masksToBounds = true
                    fresh.layer.borderColor = UIColor(hex: 0xd0d7de).cgColor
                    fresh.layer.borderWidth = 0.75
                    fresh.isUserInteractionEnabled = false
                    markerView.addSubview(fresh)
                    markerLabels[id] = fresh
                    lbl = fresh
                }
                if lbl.text != place.name {
                    lbl.text = place.name
                    lbl.sizeToFit()
                    lbl.bounds.size.width = min(lbl.bounds.width, 150)
                }
                lbl.frame.origin = CGPoint(x: pt.x + 11, y: pt.y - lbl.bounds.height / 2.0)
            } else if let oldLbl = markerLabels.removeValue(forKey: id) {
                oldLbl.removeFromSuperview()
            }
        }
    }

    // MARK: Smooth Gesture Handlers (120fps)

    @objc private func handlePan(_ g: UIPanGestureRecognizer) {
        if isPinching { return }

        let t = g.translation(in: self)
        switch g.state {
        case .began:
            stopPhysicsAndAnimation()
            isPanning = true
            panAnchorWorldPx = project(centerCoordinate, zoom: exactZoom)
            panAnchorTranslation = t
        case .changed:
            let dx = t.x - panAnchorTranslation.x
            let dy = t.y - panAnchorTranslation.y
            let nextPx = CGPoint(x: panAnchorWorldPx.x - dx, y: panAnchorWorldPx.y - dy)
            centerCoordinate = coordinate(fromWorldPx: nextPx, zoom: exactZoom)
            renderFrame(reconcileMarkers: false)
        case .ended, .cancelled:
            isPanning = false
            let vel = g.velocity(in: self)
            let speed = hypot(vel.x, vel.y)
            if speed > 80.0 {
                let maxSpeed: CGFloat = 3200.0
                let factor = speed > maxSpeed ? (maxSpeed / speed) : 1.0
                velocity = CGPoint(x: vel.x * factor, y: vel.y * factor)
                startDisplayLink()
            } else {
                reconcileMarkers()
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
            stopPhysicsAndAnimation()
            isPinching = true
            isPanning = false
            pinchStartZoom = exactZoom
            pinchAnchorCoord = coordinate(forViewPoint: loc)
        case .changed:
            guard g.numberOfTouches >= 2 else { return }
            let rawScale = max(0.15, min(6.0, Double(g.scale)))
            let nextZoom = min(maxZoom, max(minZoom, pinchStartZoom + log2(rawScale)))
            exactZoom = nextZoom
            let anchorPx = project(pinchAnchorCoord, zoom: nextZoom)
            let cx = anchorPx.x - (loc.x - mid.x)
            let cy = anchorPx.y - (loc.y - mid.y)
            centerCoordinate = coordinate(fromWorldPx: CGPoint(x: cx, y: cy), zoom: nextZoom)
            renderFrame(reconcileMarkers: false)
        case .ended, .cancelled:
            isPinching = false
            reconcileMarkers()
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
        let anchor = coordinate(forViewPoint: pt)
        let anchorPx = project(anchor, zoom: nextZoom)
        let cx = anchorPx.x - (pt.x - mid.x)
        let cy = anchorPx.y - (pt.y - mid.y)
        let targetCenter = coordinate(fromWorldPx: CGPoint(x: cx, y: cy), zoom: nextZoom)
        animateCamera(to: targetCenter, zoom: nextZoom, duration: 0.24)
    }

    @objc private func handleTwoFingerTap(_ g: UITapGestureRecognizer) {
        zoomBy(-1.0)
    }

    @objc private func handleSingleTap(_ g: UITapGestureRecognizer) {
        let pt = g.location(in: self)
        let hit = hitTest(pt, with: nil)
        if hit is UIButton { return }
        onMapTap?(coordinate(forViewPoint: pt))
    }

    @objc private func handleLongPress(_ g: UILongPressGestureRecognizer) {
        guard g.state == .began else { return }
        let pt = g.location(in: self)
        let generator = UIImpactFeedbackGenerator(style: .medium)
        generator.impactOccurred()
        onMapLongPress?(coordinate(forViewPoint: pt))
    }

    @objc private func handleMarkerTap(_ sender: UIButton) {
        guard let id = markerIdByTag[sender.tag], let place = markerPlaces[id] else { return }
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
