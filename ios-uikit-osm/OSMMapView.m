#import "OSMMapView.h"
#import <CoreGraphics/CoreGraphics.h>
#import <QuartzCore/QuartzCore.h>
#import <ImageIO/ImageIO.h>

extern void datom_mobile_log(const char *msg);

static const CGFloat OSMTileSize = 256.0;
static NSCache<NSString *, UIImage *> *OSMTileCache;
static NSURLSession *OSMSession;

static CGPoint OSMProjectExact(CLLocationCoordinate2D c, double z) {
    double n = pow(2.0, z), lat = MIN(85.05112878, MAX(-85.05112878, c.latitude));
    double x = (c.longitude + 180.0) / 360.0 * n;
    double r = lat * M_PI / 180.0;
    double y = (1.0 - log(tan(r) + 1.0 / cos(r)) / M_PI) / 2.0 * n;
    return CGPointMake(x * OSMTileSize, y * OSMTileSize);
}

@interface OSMMapView ()
@property(nonatomic,strong) UIView *canvas;
@property(nonatomic,strong) UIView *tileView;
@property(nonatomic) double exactZoom;
@property(nonatomic) double pinchStartZoom;
@property(nonatomic) NSInteger renderedTileZ;
@property(nonatomic,strong) NSMutableDictionary<NSString *, UIImageView *> *tiles;
@property(nonatomic,strong) NSMutableSet<NSString *> *inFlight;
@property(nonatomic,strong) NSMutableDictionary<NSString *, UIButton *> *pins;
@property(nonatomic,strong) UIView *userDot;
@property(nonatomic,strong) UIView *userAccRing;
@property(nonatomic,strong) CAShapeLayer *routeCasingLayer;
@property(nonatomic,strong) CAShapeLayer *routeLayer;
@property(nonatomic,strong) CAShapeLayer *measureLayer;
@property(nonatomic,strong) UIView *droppedPinView;
@property(nonatomic,copy) NSArray<NSValue *> *routeCoords;
@property(nonatomic,copy) NSArray<NSValue *> *measureCoords;
@property(nonatomic) BOOL hasDroppedPin;
@property(nonatomic) CLLocationCoordinate2D droppedPinCoord;
@property(nonatomic) BOOL hasUserLocation;
@property(nonatomic) CLLocationCoordinate2D userCoord;
@property(nonatomic) CLLocationAccuracy userAccuracy;
@property(nonatomic,strong) UILabel *attribution;
@property(nonatomic) CGPoint panOrigin;
@property(nonatomic) CGPoint pinchFocal;
@property(nonatomic) CLLocationCoordinate2D pinchAnchorCoord;
@property(nonatomic) CGSize lastLayoutSize;
@property(nonatomic, copy) NSString *activeTileLayer;
@end

@implementation OSMMapView
+ (void)initialize {
    if (self != OSMMapView.class) return;
    OSMTileCache = [NSCache new]; OSMTileCache.countLimit = 600;
    NSURLSessionConfiguration *c = [NSURLSessionConfiguration defaultSessionConfiguration];
    c.HTTPMaximumConnectionsPerHost = 8;
    c.HTTPAdditionalHeaders = @{@"User-Agent": @"DatomMaps/1.0 (iOS; UIKit OSM renderer)"};
    c.requestCachePolicy = NSURLRequestUseProtocolCachePolicy;
    c.URLCache = [[NSURLCache alloc] initWithMemoryCapacity:16*1024*1024 diskCapacity:80*1024*1024 diskPath:@"osm-tiles"];
    OSMSession = [NSURLSession sessionWithConfiguration:c];
}
- (instancetype)initWithFrame:(CGRect)frame {
    if ((self=[super initWithFrame:frame])) {
        self.clipsToBounds=YES;
        self.backgroundColor=[UIColor colorWithRed:.91 green:.93 blue:.91 alpha:1];
        self.canvas=[UIView new];
        self.canvas.clipsToBounds=NO;
        [self addSubview:self.canvas];
        self.tileView=[UIView new];
        self.tileView.clipsToBounds=NO;
        self.tileView.userInteractionEnabled=NO;
        [self.canvas addSubview:self.tileView];
        self.tiles=[NSMutableDictionary new];
        self.inFlight=[NSMutableSet new];
        self.pins=[NSMutableDictionary new];
        self.exactZoom=2.0;
        _zoomLevel=2;
        self.centerCoordinate=CLLocationCoordinate2DMake(0,0);
        self.attribution=[UILabel new];
        self.attribution.text=@"© datom.maps";
        self.attribution.font=[UIFont systemFontOfSize:10 weight:UIFontWeightSemibold];
        self.attribution.userInteractionEnabled=YES;
        [self.attribution addGestureRecognizer:[[UITapGestureRecognizer alloc] initWithTarget:self action:@selector(showAttributions:)]];
        self.attribution.textColor=UIColor.darkGrayColor;
        self.attribution.backgroundColor=[UIColor colorWithWhite:1 alpha:.82];
        self.attribution.layer.cornerRadius=4;
        self.attribution.clipsToBounds=YES;
        self.attribution.textAlignment=NSTextAlignmentCenter;
        [self addSubview:self.attribution];
        UIPanGestureRecognizer *pan=[[UIPanGestureRecognizer alloc] initWithTarget:self action:@selector(panned:)];
        pan.maximumNumberOfTouches = 1;
        [self addGestureRecognizer:pan];
        UIPinchGestureRecognizer *pinch=[[UIPinchGestureRecognizer alloc] initWithTarget:self action:@selector(pinched:)];
        [self addGestureRecognizer:pinch];
        UITapGestureRecognizer *dbl=[[UITapGestureRecognizer alloc] initWithTarget:self action:@selector(doubleTapped:)];
        dbl.numberOfTapsRequired=2;
        [self addGestureRecognizer:dbl];
        UITapGestureRecognizer *singleTap=[[UITapGestureRecognizer alloc] initWithTarget:self action:@selector(singleTapped:)];
        singleTap.numberOfTapsRequired=1;
        [singleTap requireGestureRecognizerToFail:dbl];
        singleTap.cancelsTouchesInView=NO;
        [self addGestureRecognizer:singleTap];
        UITapGestureRecognizer *twoFingerTap=[[UITapGestureRecognizer alloc] initWithTarget:self action:@selector(twoFingerTapped:)];
        twoFingerTap.numberOfTouchesRequired=2;
        [self addGestureRecognizer:twoFingerTap];
    }
    return self;
}
- (void)setZoomLevel:(NSInteger)zoomLevel {
    _zoomLevel = MIN(19, MAX(2, zoomLevel));
    self.exactZoom = (double)_zoomLevel;
}
- (CLLocationCoordinate2D)coordinateForPoint:(CGPoint)pt {
    double z = self.exactZoom > 0 ? self.exactZoom : (double)self.zoomLevel;
    CGPoint center = OSMProjectExact(self.centerCoordinate, z);
    double n = pow(2.0, z);
    double x = center.x + (pt.x - self.bounds.size.width / 2.0);
    double y = center.y + (pt.y - self.bounds.size.height / 2.0);
    double lon = x / (OSMTileSize * n) * 360.0 - 180.0;
    double merc = M_PI * (1.0 - 2.0 * y / (OSMTileSize * n));
    double lat = atan(sinh(merc)) * 180.0 / M_PI;
    return CLLocationCoordinate2DMake(MAX(-85.0, MIN(85.0, lat)), lon);
}
- (void)layoutSubviews {
    [super layoutSubviews];
    if (CGAffineTransformIsIdentity(self.canvas.transform) && !CGSizeEqualToSize(self.bounds.size, self.lastLayoutSize)) {
        self.lastLayoutSize = self.bounds.size;
        self.canvas.frame = self.bounds;
        self.tileView.transform = CGAffineTransformIdentity;
        self.tileView.frame = self.bounds;
        [self redraw];
    }
}
- (void)setMarkers:(NSArray<NSDictionary *> *)markers { _markers=[markers copy] ?: @[]; [self redraw]; }
- (void)setMapLayer:(NSString *)mapLayer {
    NSString *next = [@[@"standard",@"satellite",@"terrain",@"humanitarian",@"cycle"] containsObject:mapLayer] ? [mapLayer copy] : @"standard";
    if ([_mapLayer isEqualToString:next]) return;
    _mapLayer = next;
    for (UIView *v in self.tiles.allValues) [v removeFromSuperview];
    [self.tiles removeAllObjects];
    [self redraw];
}
- (void)setDarkMap:(BOOL)darkMap {
    _darkMap = darkMap;
    self.backgroundColor = darkMap ? [UIColor colorWithWhite:0.12 alpha:1] : [UIColor colorWithRed:.91 green:.93 blue:.91 alpha:1];
    for (UIImageView *v in self.tiles.allValues) v.alpha = darkMap ? 0.72 : 1.0;
}
- (void)setRouteCoordinates:(NSArray<NSValue *> *)coords { self.routeCoords = [coords copy]; [self redraw]; }
- (void)setMeasureCoordinates:(NSArray<NSValue *> *)coords { self.measureCoords = [coords copy]; [self redraw]; }
- (void)setDroppedPin:(CLLocationCoordinate2D)coordinate visible:(BOOL)visible {
    self.hasDroppedPin = visible;
    self.droppedPinCoord = coordinate;
    if (!visible) { [self.droppedPinView removeFromSuperview]; self.droppedPinView = nil; }
    [self redraw];
}
- (void)singleTapped:(UITapGestureRecognizer *)g {
    CGPoint pt = [g locationInView:self];
    UIView *hit = [self hitTest:pt withEvent:nil];
    if ([hit isKindOfClass:UIButton.class] || hit == self.attribution) return;
    if (self.mapTapHandler) self.mapTapHandler([self coordinateForPoint:pt]);
}
- (void)recenterOn:(CLLocationCoordinate2D)c { self.centerCoordinate=c; [self redraw]; }
- (void)flyToCoordinate:(CLLocationCoordinate2D)c zoom:(NSInteger)z {
    NSInteger targetZ = MIN(19, MAX(2, z));
    [self.canvas.layer removeAllAnimations];
    self.canvas.transform = CGAffineTransformIdentity;
    self.canvas.alpha = 1.0;
    self.centerCoordinate = c;
    self.zoomLevel = targetZ;
    [self redraw];
    self.canvas.transform = CGAffineTransformMakeScale(0.88, 0.88);
    [UIView animateWithDuration:0.24 delay:0 options:UIViewAnimationOptionCurveEaseOut|UIViewAnimationOptionAllowUserInteraction animations:^{
        self.canvas.transform = CGAffineTransformIdentity;
    } completion:nil];
    if (self.cameraHandler) self.cameraHandler(self.centerCoordinate, self.zoomLevel);
}
- (void)setUserLocation:(CLLocationCoordinate2D)c accuracy:(CLLocationAccuracy)acc {
    self.hasUserLocation = YES;
    self.userCoord = c;
    self.userAccuracy = MAX(10.0, acc);
    [self redraw];
}
- (void)zoomBy:(NSInteger)d {
    double cur = self.exactZoom > 0 ? self.exactZoom : (double)self.zoomLevel;
    double next = MIN(19.0, MAX(2.0, round(cur) + d));
    if (fabs(next - cur) < 0.05) return;
    CGFloat s = pow(2.0, next - cur);
    [self.canvas.layer removeAllAnimations];
    [UIView animateWithDuration:0.20 delay:0 options:UIViewAnimationOptionCurveEaseOut|UIViewAnimationOptionAllowUserInteraction animations:^{
        self.canvas.transform = CGAffineTransformMakeScale(s, s);
    } completion:^(BOOL finished) {
        if (!finished) return;
        self.canvas.transform = CGAffineTransformIdentity;
        self.exactZoom = next;
        _zoomLevel = (NSInteger)llround(next);
        [self redraw];
        if(self.cameraHandler) self.cameraHandler(self.centerCoordinate, self.zoomLevel);
    }];
}
- (void)doubleTapped:(UITapGestureRecognizer *)g {
    CGPoint pt = [g locationInView:self];
    CGPoint mid = CGPointMake(self.bounds.size.width / 2.0, self.bounds.size.height / 2.0);
    double cur = self.exactZoom > 0 ? self.exactZoom : (double)self.zoomLevel;
    double next = MIN(19.0, cur + 1.0);
    if (next <= cur + 0.01) return;
    CLLocationCoordinate2D anchor = [self coordinateForPoint:pt];
    CGFloat s = pow(2.0, next - cur);
    CGFloat tx = (mid.x - pt.x) * (s - 1.0) / 1.0; // keep pt visually zooming toward center
    CGAffineTransform tr = CGAffineTransformTranslate(CGAffineTransformMakeTranslation(pt.x - mid.x, pt.y - mid.y), 0, 0);
    tr = CGAffineTransformScale(tr, s, s);
    tr = CGAffineTransformTranslate(tr, -(pt.x - mid.x), -(pt.y - mid.y));
    (void)tx;
    [self.canvas.layer removeAllAnimations];
    [UIView animateWithDuration:0.22 delay:0 options:UIViewAnimationOptionCurveEaseOut|UIViewAnimationOptionAllowUserInteraction animations:^{
        self.canvas.transform = tr;
    } completion:^(BOOL finished) {
        if (!finished) return;
        self.canvas.transform = CGAffineTransformIdentity;
        self.exactZoom = next;
        _zoomLevel = (NSInteger)llround(next);
        CGPoint anchorPx = OSMProjectExact(anchor, next);
        double n = pow(2.0, next);
        double cx = anchorPx.x - (pt.x - mid.x);
        double cy = anchorPx.y - (pt.y - mid.y);
        double lon = cx / (OSMTileSize * n) * 360.0 - 180.0;
        double merc = M_PI * (1.0 - 2.0 * cy / (OSMTileSize * n));
        double lat = atan(sinh(merc)) * 180.0 / M_PI;
        self.centerCoordinate = CLLocationCoordinate2DMake(MAX(-85.0, MIN(85.0, lat)), lon);
        [self redraw];
        if(self.cameraHandler) self.cameraHandler(self.centerCoordinate, self.zoomLevel);
    }];
}
- (void)twoFingerTapped:(UITapGestureRecognizer *)g { [self zoomBy:-1]; }
- (void)pinched:(UIPinchGestureRecognizer *)g {
    CGPoint loc = [g locationInView:self];
    CGPoint mid = CGPointMake(self.bounds.size.width / 2.0, self.bounds.size.height / 2.0);
    if (g.state == UIGestureRecognizerStateBegan) {
        [self.canvas.layer removeAllAnimations];
        self.canvas.transform = CGAffineTransformIdentity;
        self.pinchFocal = loc;
        self.pinchAnchorCoord = [self coordinateForPoint:loc];
        self.pinchStartZoom = self.exactZoom > 0 ? self.exactZoom : (double)self.zoomLevel;
    } else if (g.state == UIGestureRecognizerStateChanged) {
        double rawScale = MAX(0.15, MIN(6.0, g.scale));
        double clampedZoom = MIN(19.5, MAX(2.0, self.pinchStartZoom + log2(rawScale)));
        CGFloat s = pow(2.0, clampedZoom - self.pinchStartZoom);
        CGFloat dx = (loc.x - mid.x) - s * (self.pinchFocal.x - mid.x);
        CGFloat dy = (loc.y - mid.y) - s * (self.pinchFocal.y - mid.y);
        CGAffineTransform tr = CGAffineTransformMakeTranslation(dx, dy);
        tr = CGAffineTransformScale(tr, s, s);
        self.canvas.transform = tr;
    } else if (g.state == UIGestureRecognizerStateEnded || g.state == UIGestureRecognizerStateCancelled) {
        double rawScale = MAX(0.15, MIN(6.0, g.scale));
        double nextZ = MIN(19.5, MAX(2.0, self.pinchStartZoom + log2(rawScale)));
        self.canvas.transform = CGAffineTransformIdentity;
        self.exactZoom = nextZ;
        _zoomLevel = MIN(19, MAX(2, (NSInteger)llround(nextZ)));
        CGPoint anchorPx = OSMProjectExact(self.pinchAnchorCoord, nextZ);
        double n = pow(2.0, nextZ);
        double cx = anchorPx.x - (loc.x - mid.x);
        double cy = anchorPx.y - (loc.y - mid.y);
        double lon = cx / (OSMTileSize * n) * 360.0 - 180.0;
        double merc = M_PI * (1.0 - 2.0 * cy / (OSMTileSize * n));
        double lat = atan(sinh(merc)) * 180.0 / M_PI;
        self.centerCoordinate = CLLocationCoordinate2DMake(MAX(-85.0, MIN(85.0, lat)), lon);
        [self redraw];
        if(self.cameraHandler) self.cameraHandler(self.centerCoordinate, self.zoomLevel);
        g.scale = 1.0;
    }
}
- (void)panned:(UIPanGestureRecognizer *)g {
    CGPoint t = [g translationInView:self];
    double z = self.exactZoom > 0 ? self.exactZoom : (double)self.zoomLevel;
    if (g.state == UIGestureRecognizerStateBegan) {
        CALayer *pres = self.canvas.layer.presentationLayer;
        if (pres && !CGAffineTransformIsIdentity(pres.affineTransform)) {
            CGAffineTransform cur = pres.affineTransform;
            [self.canvas.layer removeAllAnimations];
            double n = pow(2.0, z);
            CGPoint origin = OSMProjectExact(self.centerCoordinate, z);
            double x = origin.x - cur.tx, y = origin.y - cur.ty;
            double lon = x / (OSMTileSize * n) * 360.0 - 180.0;
            double merc = M_PI * (1.0 - 2.0 * y / (OSMTileSize * n));
            double lat = atan(sinh(merc)) * 180.0 / M_PI;
            self.canvas.transform = CGAffineTransformIdentity;
            self.centerCoordinate = CLLocationCoordinate2DMake(MAX(-85.0, MIN(85.0, lat)), lon);
            [self redraw];
        } else {
            [self.canvas.layer removeAllAnimations];
            self.canvas.transform = CGAffineTransformIdentity;
        }
        self.panOrigin = OSMProjectExact(self.centerCoordinate, z);
    } else if (g.state == UIGestureRecognizerStateChanged) {
        if (fabs(t.x) > 180.0 || fabs(t.y) > 180.0) {
            double n = pow(2.0, z), x = self.panOrigin.x - t.x, y = self.panOrigin.y - t.y;
            double lon = x / (OSMTileSize * n) * 360.0 - 180.0;
            double merc = M_PI * (1.0 - 2.0 * y / (OSMTileSize * n));
            double lat = atan(sinh(merc)) * 180.0 / M_PI;
            self.canvas.transform = CGAffineTransformIdentity;
            self.centerCoordinate = CLLocationCoordinate2DMake(MAX(-85.0, MIN(85.0, lat)), lon);
            self.panOrigin = OSMProjectExact(self.centerCoordinate, z);
            [g setTranslation:CGPointZero inView:self];
            [self redraw];
        } else {
            self.canvas.transform = CGAffineTransformMakeTranslation(t.x, t.y);
        }
    } else if (g.state == UIGestureRecognizerStateEnded || g.state == UIGestureRecognizerStateCancelled) {
        CGPoint v = [g velocityInView:self];
        CGFloat dx = t.x + MAX(-240.0, MIN(240.0, v.x * 0.16));
        CGFloat dy = t.y + MAX(-240.0, MIN(240.0, v.y * 0.16));
        double n = pow(2.0, z), x = self.panOrigin.x - dx, y = self.panOrigin.y - dy;
        double lon = x / (OSMTileSize * n) * 360.0 - 180.0;
        double merc = M_PI * (1.0 - 2.0 * y / (OSMTileSize * n));
        double lat = atan(sinh(merc)) * 180.0 / M_PI;
        [UIView animateWithDuration:0.22 delay:0 options:UIViewAnimationOptionCurveEaseOut|UIViewAnimationOptionAllowUserInteraction animations:^{
            self.canvas.transform = CGAffineTransformMakeTranslation(dx, dy);
        } completion:^(BOOL finished) {
            if (!finished) return;
            self.canvas.transform = CGAffineTransformIdentity;
            self.centerCoordinate = CLLocationCoordinate2DMake(MAX(-85.0, MIN(85.0, lat)), lon);
            [self redraw];
            if(self.cameraHandler) self.cameraHandler(self.centerCoordinate, self.zoomLevel);
        }];
    }
}
- (void)requestTileZ:(NSInteger)z x:(NSInteger)x y:(NSInteger)y image:(UIImageView *)view {
    if (view.tag == 2 && view.image != nil) return;
    NSInteger n=1<<z; x=((x%n)+n)%n; if(y<0||y>=n)return;
    NSString *layerName = self.mapLayer ?: @"standard";
    NSString *key=[NSString stringWithFormat:@"%@/%ld/%ld/%ld",layerName,(long)z,(long)x,(long)y];
    UIImage *cached=[OSMTileCache objectForKey:key];
    if(cached){view.image=cached;view.tag=2;return;}
    if(view.image == nil && z > 2){
        NSString *pkey=[NSString stringWithFormat:@"%@/%ld/%ld/%ld",layerName,(long)(z-1),(long)(x>>1),(long)(y>>1)];
        UIImage *parent=[OSMTileCache objectForKey:pkey];
        if(parent && parent.CGImage){
            size_t pw = CGImageGetWidth(parent.CGImage), ph = CGImageGetHeight(parent.CGImage);
            CGRect crop = CGRectMake((x & 1) * (pw/2.0), (y & 1) * (ph/2.0), pw/2.0, ph/2.0);
            CGImageRef sub = CGImageCreateWithImageInRect(parent.CGImage, crop);
            if(sub){ view.image = [UIImage imageWithCGImage:sub]; view.tag = 1; CGImageRelease(sub); }
        }
    }
    if([self.inFlight containsObject:key]) return;
    [self.inFlight addObject:key];
    NSString *urlStr = nil;
    if ([layerName isEqual:@"satellite"]) {
        urlStr = [NSString stringWithFormat:@"https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/%ld/%ld/%ld", (long)z, (long)y, (long)x];
    } else if ([layerName isEqual:@"terrain"]) {
        urlStr = [NSString stringWithFormat:@"https://tile.opentopomap.org/%ld/%ld/%ld.png", (long)z, (long)x, (long)y];
    } else if ([layerName isEqual:@"humanitarian"]) {
        urlStr = [NSString stringWithFormat:@"https://tile.openstreetmap.fr/hot/%ld/%ld/%ld.png", (long)z, (long)x, (long)y];
    } else if ([layerName isEqual:@"cycle"]) {
        urlStr = [NSString stringWithFormat:@"https://tile.openstreetmap.fr/cycle/%ld/%ld/%ld.png", (long)z, (long)x, (long)y];
    } else {
        urlStr = [NSString stringWithFormat:@"https://tile.openstreetmap.org/%ld/%ld/%ld.png", (long)z, (long)x, (long)y];
    }
    NSURL *url=[NSURL URLWithString:urlStr];
    NSMutableURLRequest *req=[NSMutableURLRequest requestWithURL:url];
    [req setValue:@"DatomMaps/1.0 (iOS; UIKit OSM renderer)" forHTTPHeaderField:@"User-Agent"];
    // Show a previously viewed tile while NSURLSession validates its cache entry.
    // Keep this lookup off the main thread because NSURLCache can read from disk.
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        NSCachedURLResponse *entry = [OSMSession.configuration.URLCache cachedResponseForRequest:req];
        UIImage *image = entry.data.length ? [UIImage imageWithData:entry.data] : nil;
        UIImage *preview = image ? ([image imageByPreparingForDisplay] ?: image) : nil;
        if (preview) dispatch_async(dispatch_get_main_queue(), ^{
            if (view.tag != 2 && [view.superview isEqual:self.tileView] &&
                [layerName isEqualToString:self.mapLayer ?: @"standard"]) {
                view.image = preview;
                view.tag = 1;
            }
        });
    });
    [[OSMSession dataTaskWithRequest:req completionHandler:^(NSData *d,NSURLResponse *r,NSError *e){
        NSHTTPURLResponse *hr = [r isKindOfClass:NSHTTPURLResponse.class] ? (NSHTTPURLResponse *)r : nil;
        UIImage *ready = nil;
        if (!e && (!hr || hr.statusCode == 200) && d.length) {
            UIImage *im = [UIImage imageWithData:d];
            if (im) {
                ready = [im imageByPreparingForDisplay] ?: im;
                [OSMTileCache setObject:ready forKey:key];
            }
        }
        dispatch_async(dispatch_get_main_queue(),^{
            [self.inFlight removeObject:key];
            if(ready && [view.superview isEqual:self.tileView]){ view.image = ready; view.tag = 2; }
        });
    }] resume];
}
- (void)redraw {
    if(self.bounds.size.width<1||self.bounds.size.height<1)return;
    double ez = self.exactZoom > 0 ? self.exactZoom : (double)self.zoomLevel;
    NSInteger tileZ = MIN(19, MAX(2, (NSInteger)llround(ez)));
    CGFloat fracScale = pow(2.0, ez - (double)tileZ);
    self.tileView.transform = CGAffineTransformIdentity;
    self.tileView.frame = self.bounds;
    CGPoint tileCenter = OSMProjectExact(self.centerCoordinate, (double)tileZ);
    NSInteger n = 1 << tileZ;
    CGFloat halfW = (self.bounds.size.width / 2.0) / MAX(0.5, fracScale);
    CGFloat halfH = (self.bounds.size.height / 2.0) / MAX(0.5, fracScale);
    NSInteger minX = floor((tileCenter.x - halfW) / OSMTileSize) - 1, maxX = floor((tileCenter.x + halfW) / OSMTileSize) + 1;
    NSInteger minY = floor((tileCenter.y - halfH) / OSMTileSize) - 1, maxY = floor((tileCenter.y + halfH) / OSMTileSize) + 1;
    NSMutableSet *keep = [NSMutableSet new];
    for(NSInteger x = minX; x <= maxX; x++) for(NSInteger y = minY; y <= maxY; y++){
        NSInteger tx = ((x % n) + n) % n;
        NSString *key = [NSString stringWithFormat:@"%ld/%ld/%ld", (long)tileZ, (long)tx, (long)y];
        [keep addObject:key];
        UIImageView *v = self.tiles[key];
        if(!v){
            v = [[UIImageView alloc] initWithFrame:CGRectZero];
            v.contentMode = UIViewContentModeScaleToFill;
            v.backgroundColor = self.darkMap ? [UIColor colorWithWhite:.16 alpha:1] : [UIColor colorWithWhite:.92 alpha:1];
            v.alpha = self.darkMap ? 0.72 : 1.0;
            [self.tileView addSubview:v];
            self.tiles[key] = v;
        }
        v.frame = CGRectMake(x * OSMTileSize - tileCenter.x + self.bounds.size.width / 2.0,
                             y * OSMTileSize - tileCenter.y + self.bounds.size.height / 2.0,
                             OSMTileSize, OSMTileSize);
        [self requestTileZ:tileZ x:x y:y image:v];
    }
    for(NSString *k in self.tiles.allKeys.copy) if(![keep containsObject:k]){ [self.tiles[k] removeFromSuperview]; [self.tiles removeObjectForKey:k]; }
    self.tileView.transform = CGAffineTransformMakeScale(fracScale, fracScale);
    [self.canvas sendSubviewToBack:self.tileView];

    CGPoint center = OSMProjectExact(self.centerCoordinate, ez);
    NSMutableSet *keepPins=[NSMutableSet new];
    NSMutableDictionary<NSString *, NSMutableArray<NSDictionary *> *> *groups=[NSMutableDictionary new];
    CGFloat w = self.bounds.size.width, h = self.bounds.size.height;
    for(NSDictionary *m in self.markers){
        NSString *pid=[m[@"id"] isKindOfClass:NSString.class]?m[@"id"]:@""; if(!pid.length)continue;
        CLLocationCoordinate2D c=CLLocationCoordinate2DMake([m[@"lat"] doubleValue],[m[@"lng"] doubleValue]);
        CGPoint p=OSMProjectExact(c, ez);
        CGPoint screen=CGPointMake(p.x-center.x+w/2,p.y-center.y+h/2);
        if(screen.x < -50 || screen.x > w + 50 || screen.y < -50 || screen.y > h + 50) continue;
        NSString *cell=[NSString stringWithFormat:@"%ld:%ld",(long)floor(screen.x/44),(long)floor(screen.y/44)];
        if(!groups[cell])groups[cell]=[NSMutableArray new];
        [groups[cell] addObject:@{@"row":m,@"point":[NSValue valueWithCGPoint:screen],@"coord":[NSValue valueWithCGPoint:CGPointMake(c.latitude,c.longitude)]}];
    }
    for(NSString *cell in groups){
        NSArray *group=groups[cell]; BOOL cluster=group.count>1; NSDictionary *first=group.firstObject; CGPoint point=[first[@"point"] CGPointValue],coord=[first[@"coord"] CGPointValue];
        NSString *pid=cluster?[NSString stringWithFormat:@"cluster:%@",cell]:([first[@"row"][@"id"] isKindOfClass:NSString.class]?first[@"row"][@"id"]:@"");
        [keepPins addObject:pid];
        UIButton *b=self.pins[pid];
        CGFloat size=cluster?42:34;
        if(!b){
            b=[UIButton buttonWithType:UIButtonTypeSystem];
            b.layer.cornerRadius=size/2;
            [b setTitleColor:UIColor.whiteColor forState:UIControlStateNormal];
            [b addTarget:self action:@selector(pinTapped:) forControlEvents:UIControlEventTouchUpInside];
            [self.canvas addSubview:b];
            self.pins[pid]=b;
        }
        b.frame=CGRectMake(point.x-size/2,point.y-size, size, size+8);
        b.backgroundColor=cluster?UIColor.systemIndigoColor:UIColor.systemRedColor;
        [b setTitle:cluster?[NSString stringWithFormat:@"%lu",(unsigned long)group.count]:@"●" forState:UIControlStateNormal];
        b.accessibilityIdentifier=pid;
        b.accessibilityValue=[NSString stringWithFormat:@"%.8f,%.8f",coord.x,coord.y];
    }
    for(NSString *k in self.pins.allKeys.copy)if(![keepPins containsObject:k]){[self.pins[k] removeFromSuperview];[self.pins removeObjectForKey:k];}
    // Route polyline (white casing + Google Maps blue)
    if (self.routeCoords.count >= 2) {
        UIBezierPath *rp = [UIBezierPath bezierPath];
        BOOL first = YES;
        for (NSValue *val in self.routeCoords) {
            CGPoint ll = [val CGPointValue];
            CGPoint pp = OSMProjectExact(CLLocationCoordinate2DMake(ll.x, ll.y), ez);
            CGPoint sp = CGPointMake(pp.x - center.x + w/2, pp.y - center.y + h/2);
            if (first) { [rp moveToPoint:sp]; first = NO; } else { [rp addLineToPoint:sp]; }
        }
        if (!self.routeCasingLayer) {
            self.routeCasingLayer = [CAShapeLayer layer];
            self.routeCasingLayer.fillColor = UIColor.clearColor.CGColor;
            self.routeCasingLayer.strokeColor = UIColor.whiteColor.CGColor;
            self.routeCasingLayer.lineWidth = 9.0;
            self.routeCasingLayer.lineCap = kCALineCapRound;
            self.routeCasingLayer.lineJoin = kCALineJoinRound;
            [self.canvas.layer addSublayer:self.routeCasingLayer];
        }
        if (!self.routeLayer) {
            self.routeLayer = [CAShapeLayer layer];
            self.routeLayer.fillColor = UIColor.clearColor.CGColor;
            self.routeLayer.strokeColor = [UIColor colorWithRed:0.10 green:0.45 blue:0.91 alpha:1].CGColor;
            self.routeLayer.lineWidth = 5.5;
            self.routeLayer.lineCap = kCALineCapRound;
            self.routeLayer.lineJoin = kCALineJoinRound;
            [self.canvas.layer addSublayer:self.routeLayer];
        }
        self.routeCasingLayer.path = rp.CGPath;
        self.routeLayer.path = rp.CGPath;
    } else {
        [self.routeCasingLayer removeFromSuperlayer]; self.routeCasingLayer = nil;
        [self.routeLayer removeFromSuperlayer]; self.routeLayer = nil;
    }
    // Measure distance dashed polyline
    if (self.measureCoords.count >= 2) {
        UIBezierPath *mp = [UIBezierPath bezierPath];
        BOOL first = YES;
        for (NSValue *val in self.measureCoords) {
            CGPoint ll = [val CGPointValue];
            CGPoint pp = OSMProjectExact(CLLocationCoordinate2DMake(ll.x, ll.y), ez);
            CGPoint sp = CGPointMake(pp.x - center.x + w/2, pp.y - center.y + h/2);
            if (first) { [mp moveToPoint:sp]; first = NO; } else { [mp addLineToPoint:sp]; }
        }
        if (!self.measureLayer) {
            self.measureLayer = [CAShapeLayer layer];
            self.measureLayer.fillColor = UIColor.clearColor.CGColor;
            self.measureLayer.strokeColor = UIColor.labelColor.CGColor;
            self.measureLayer.lineWidth = 3.0;
            self.measureLayer.lineDashPattern = @[@6, @6];
            [self.canvas.layer addSublayer:self.measureLayer];
        }
        self.measureLayer.path = mp.CGPath;
    } else {
        [self.measureLayer removeFromSuperlayer]; self.measureLayer = nil;
    }
    // Dropped pin
    if (self.hasDroppedPin) {
        CGPoint dp = OSMProjectExact(self.droppedPinCoord, ez);
        CGPoint ds = CGPointMake(dp.x - center.x + w/2, dp.y - center.y + h/2);
        if (!self.droppedPinView) {
            UIImageView *iv = [[UIImageView alloc] initWithImage:[UIImage systemImageNamed:@"mappin.circle.fill"]];
            iv.tintColor = UIColor.systemRedColor;
            iv.backgroundColor = UIColor.whiteColor;
            iv.layer.cornerRadius = 15;
            iv.layer.shadowOpacity = 0.35;
            iv.layer.shadowRadius = 4;
            iv.userInteractionEnabled = NO;
            [self.canvas addSubview:iv];
            self.droppedPinView = iv;
        }
        self.droppedPinView.frame = CGRectMake(ds.x - 15, ds.y - 30, 30, 30);
        [self.canvas bringSubviewToFront:self.droppedPinView];
    }
    if(self.hasUserLocation){
        CGPoint up = OSMProjectExact(self.userCoord, ez);
        CGPoint us = CGPointMake(up.x - center.x + w/2, up.y - center.y + h/2);
        double metersPerPx = 156543.03392 * cos(self.userCoord.latitude * M_PI / 180.0) / pow(2.0, ez);
        CGFloat ringR = MAX(18.0, MIN(90.0, self.userAccuracy / MAX(0.1, metersPerPx)));
        if(!self.userAccRing){
            self.userAccRing = [UIView new];
            self.userAccRing.userInteractionEnabled = NO;
            self.userAccRing.backgroundColor = [UIColor.systemBlueColor colorWithAlphaComponent:0.16];
            self.userAccRing.layer.borderColor = [UIColor.systemBlueColor colorWithAlphaComponent:0.45].CGColor;
            self.userAccRing.layer.borderWidth = 1.0;
            [self.canvas addSubview:self.userAccRing];
        }
        self.userAccRing.frame = CGRectMake(us.x - ringR, us.y - ringR, ringR*2, ringR*2);
        self.userAccRing.layer.cornerRadius = ringR;
        if(!self.userDot){
            self.userDot = [UIView new];
            self.userDot.userInteractionEnabled = NO;
            self.userDot.backgroundColor = UIColor.systemBlueColor;
            self.userDot.layer.borderColor = UIColor.whiteColor.CGColor;
            self.userDot.layer.borderWidth = 3.0;
            self.userDot.layer.cornerRadius = 9.0;
            self.userDot.layer.shadowOpacity = 0.3;
            self.userDot.layer.shadowRadius = 4;
            [self.canvas addSubview:self.userDot];
        }
        self.userDot.frame = CGRectMake(us.x - 9, us.y - 9, 18, 18);
        [self.canvas bringSubviewToFront:self.userAccRing];
        [self.canvas bringSubviewToFront:self.userDot];
    }
    self.attribution.frame=CGRectMake(7,self.bounds.size.height-22,86,16);[self bringSubviewToFront:self.attribution];
}
- (void)showAttributions:(id)sender {
    UIViewController *vc = self.window.rootViewController;
    while (vc.presentedViewController) vc = vc.presentedViewController;
    if (!vc) return;
    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"Data & Map Attributions"
        message:@"© datom.maps\n\n• Overture Maps Foundation\n• © OpenStreetMap contributors (ODbL)\n• Other public data sources"
        preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
    [vc presentViewController:a animated:YES completion:nil];
}
- (void)pinTapped:(UIButton *)b { if([b.accessibilityIdentifier hasPrefix:@"cluster:"]){NSArray *c=[b.accessibilityValue componentsSeparatedByString:@","];if(c.count==2){self.centerCoordinate=CLLocationCoordinate2DMake([c[0] doubleValue],[c[1] doubleValue]);[self zoomBy:1];}return;} if(self.selectionHandler)self.selectionHandler(b.accessibilityIdentifier); }
@end
