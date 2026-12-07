#import <UIKit/UIKit.h>
#import <CoreLocation/CoreLocation.h>

@interface OSMMapView : UIView
@property(nonatomic) CLLocationCoordinate2D centerCoordinate;
@property(nonatomic) NSInteger zoomLevel;
@property(nonatomic, copy) NSArray<NSDictionary *> *markers;
@property(nonatomic, copy) NSString *mapLayer;
@property(nonatomic, copy) void (^selectionHandler)(NSString *placeID);
@property(nonatomic, copy) void (^cameraHandler)(CLLocationCoordinate2D coordinate, NSInteger zoom);
- (void)zoomBy:(NSInteger)delta;
- (void)recenterOn:(CLLocationCoordinate2D)coordinate;
- (void)flyToCoordinate:(CLLocationCoordinate2D)coordinate zoom:(NSInteger)zoom;
- (void)setUserLocation:(CLLocationCoordinate2D)coordinate accuracy:(CLLocationAccuracy)accuracy;
@end
