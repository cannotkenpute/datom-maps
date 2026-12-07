#import <UIKit/UIKit.h>
#import <CoreLocation/CoreLocation.h>

@interface OSMMapView : UIView
@property(nonatomic) CLLocationCoordinate2D centerCoordinate;
@property(nonatomic) NSInteger zoomLevel;
@property(nonatomic, copy) NSArray<NSDictionary *> *markers;
@property(nonatomic, copy) void (^selectionHandler)(NSString *placeID);
- (void)zoomBy:(NSInteger)delta;
- (void)recenterOn:(CLLocationCoordinate2D)coordinate;
@end
