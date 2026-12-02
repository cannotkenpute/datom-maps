// Compile with ARC and an iOS 15+ deployment target; link UIKit, MapKit,
// and CoreLocation. Copy places.json and search.edn into the main bundle.
#import <UIKit/UIKit.h>
#import <MapKit/MapKit.h>
#import <CoreLocation/CoreLocation.h>
#import <math.h>
#import <string.h>

// Bridge contract: register on the main thread before calling run, also on
// the main thread. A query is borrowed UTF-8, valid until callback return.
// Emit each matching catalog ID synchronously on that same thread, in rank
// order. Native copies each result; no callback means search is unavailable.
#define DATOM_EXPORT __attribute__((visibility("default")))
static void (*SearchCallback)(const char *query);
static NSMutableOrderedSet<NSString *> *ActiveMatches;

// The cached UTF-8 pointer remains valid for the life of the process.
DATOM_EXPORT const char *datom_maps_search_index_path(void) {
    static NSString *path;
    static const char *utf8Path;
    static dispatch_once_t once;
    dispatch_once(&once, ^{
        path = [[NSBundle.mainBundle URLForResource:@"search" withExtension:@"edn"].path copy];
        if (path) utf8Path = strdup(path.UTF8String);
    });
    return utf8Path;
}

DATOM_EXPORT void datom_maps_set_search(void (*callback)(const char *query)) {
    if ([NSThread isMainThread]) SearchCallback = callback;
}

DATOM_EXPORT void datom_maps_search_result(const char *placeID) {
    if (![NSThread isMainThread] || !ActiveMatches || !placeID) return;
    NSString *identifier = [NSString stringWithUTF8String:placeID];
    if (identifier.length) [ActiveMatches addObject:identifier];
}

static NSString *Text(id value) {
    return [value isKindOfClass:NSString.class] ? value : nil;
}

static BOOL CoordinateValue(id value) {
    return [value isKindOfClass:NSNumber.class] &&
        CFGetTypeID((__bridge CFTypeRef)value) != CFBooleanGetTypeID() &&
        isfinite([value doubleValue]);
}

@interface DMMapController : UIViewController <UISearchBarDelegate, UITableViewDataSource,
    UITableViewDelegate, MKMapViewDelegate, CLLocationManagerDelegate>
@property(nonatomic, strong) MKMapView *map;
@property(nonatomic, strong) UISearchBar *search;
@property(nonatomic, strong) UILabel *status;
@property(nonatomic, strong) UITableView *table;
@property(nonatomic, strong) UIButton *locateButton;
@property(nonatomic, strong) NSDictionary<NSString *, MKPointAnnotation *> *places;
@property(nonatomic, strong) NSArray<MKPointAnnotation *> *results;
@property(nonatomic, strong) CLLocationManager *locationManager;
@property(nonatomic) BOOL awaitingAuthorization;
@property(nonatomic) BOOL fittedCatalog;
@end

@implementation DMMapController

- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = UIColor.systemBackgroundColor;
    self.results = @[];
    self.search = [UISearchBar new];
    self.search.placeholder = @"Search places";
    self.search.delegate = self;
    self.search.searchTextField.clearButtonMode = UITextFieldViewModeAlways;
    self.search.searchTextField.returnKeyType = UIReturnKeySearch;

    self.map = [MKMapView new];
    self.map.delegate = self;
    [self.map registerClass:MKMarkerAnnotationView.class forAnnotationViewWithReuseIdentifier:@"Place"];

    self.table = [[UITableView alloc] initWithFrame:CGRectZero style:UITableViewStylePlain];
    self.table.dataSource = self;
    self.table.delegate = self;
    self.table.hidden = YES;

    self.status = [UILabel new];
    self.status.numberOfLines = 0;
    self.status.font = [UIFont preferredFontForTextStyle:UIFontTextStyleFootnote];
    self.status.adjustsFontForContentSizeCategory = YES;
    self.status.textColor = UIColor.secondaryLabelColor;
    self.status.accessibilityTraits |= UIAccessibilityTraitUpdatesFrequently;
    [self.status setContentCompressionResistancePriority:UILayoutPriorityRequired forAxis:UILayoutConstraintAxisVertical];

    self.locateButton = [UIButton buttonWithType:UIButtonTypeSystem];
    [self.locateButton setTitle:@"My Location" forState:UIControlStateNormal];
    [self.locateButton addTarget:self action:@selector(locate:) forControlEvents:UIControlEventTouchUpInside];

    UIStackView *stack = [[UIStackView alloc] initWithArrangedSubviews:@[
        self.search, self.status, self.map, self.table, self.locateButton
    ]];
    stack.axis = UILayoutConstraintAxisVertical;
    stack.translatesAutoresizingMaskIntoConstraints = NO;
    [self.view addSubview:stack];
    UILayoutGuide *safe = self.view.safeAreaLayoutGuide;
    NSLayoutConstraint *tableHeight = [self.table.heightAnchor constraintEqualToAnchor:self.map.heightAnchor multiplier:0.8];
    tableHeight.priority = UILayoutPriorityDefaultHigh;
    [NSLayoutConstraint activateConstraints:@[
        [stack.topAnchor constraintEqualToAnchor:safe.topAnchor],
        [stack.bottomAnchor constraintEqualToAnchor:safe.bottomAnchor],
        [stack.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor],
        [stack.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor],
        [self.locateButton.heightAnchor constraintGreaterThanOrEqualToConstant:44],
        tableHeight
    ]];
    [self loadCatalog];
    self.search.userInteractionEnabled = self.places.count > 0 && SearchCallback != NULL;
    self.search.alpha = self.search.userInteractionEnabled ? 1.0 : 0.55;
    if (!self.places.count) self.status.text = @"No places could be loaded from places.json.";
    else if (!SearchCallback) self.status.text = @"Search unavailable: Jolt is not connected.";
    self.status.hidden = self.status.text.length == 0;
}

- (void)loadCatalog {
    NSURL *url = [NSBundle.mainBundle URLForResource:@"places" withExtension:@"json"];
    NSData *data = url ? [NSData dataWithContentsOfURL:url options:0 error:NULL] : nil;
    id catalog = data ? [NSJSONSerialization JSONObjectWithData:data options:0 error:NULL] : nil;
    NSMutableDictionary<NSString *, MKPointAnnotation *> *places = [NSMutableDictionary dictionary];
    if ([catalog isKindOfClass:NSArray.class]) {
        for (id item in catalog) {
            if (![item isKindOfClass:NSDictionary.class]) continue;
            NSDictionary *row = item;
            NSString *identifier = Text(row[@"id"]);
            if (!identifier.length || places[identifier] ||
                !CoordinateValue(row[@"lat"]) || !CoordinateValue(row[@"lon"])) continue;
            CLLocationCoordinate2D coordinate = CLLocationCoordinate2DMake([row[@"lat"] doubleValue], [row[@"lon"] doubleValue]);
            if (!CLLocationCoordinate2DIsValid(coordinate)) continue;
            MKPointAnnotation *place = [MKPointAnnotation new];
            place.coordinate = coordinate;
            NSString *name = Text(row[@"name"]);
            place.title = name.length ? name : @"Unnamed place";
            place.subtitle = Text(row[@"address"]);
            places[identifier] = place;
        }
    }
    self.places = [places copy];
    [self.map addAnnotations:self.places.allValues];
}

- (void)viewDidAppear:(BOOL)animated {
    [super viewDidAppear:animated];
    if (self.places.count && !self.fittedCatalog) {
        [self.map showAnnotations:self.places.allValues animated:NO];
        self.fittedCatalog = YES;
    }
}

- (void)showResults:(NSArray<MKPointAnnotation *> *)results message:(NSString *)message {
    self.results = results;
    self.table.hidden = results.count == 0;
    [self.table reloadData];
    if (results.count) [self.table setContentOffset:CGPointZero animated:NO];
    self.status.text = message;
    self.status.hidden = message.length == 0;
}

- (void)searchBar:(UISearchBar *)searchBar textDidChange:(NSString *)searchText {
    [self showResults:@[] message:nil];
}

- (void)searchBarSearchButtonClicked:(UISearchBar *)searchBar {
    [searchBar resignFirstResponder];
    NSString *query = [searchBar.text stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    if (!query.length || ActiveMatches) return;
    if (!SearchCallback) {
        [self showResults:@[] message:@"Search unavailable: Jolt is not connected."];
        return;
    }
    ActiveMatches = [NSMutableOrderedSet orderedSet];
    SearchCallback(query.UTF8String);
    NSArray<NSString *> *identifiers = ActiveMatches.array;
    ActiveMatches = nil;
    NSMutableArray<MKPointAnnotation *> *matches = [NSMutableArray array];
    for (NSString *identifier in identifiers) {
        MKPointAnnotation *place = self.places[identifier];
        if (place) [matches addObject:place];
    }
    NSString *message = nil;
    if (!matches.count) message = identifiers.count ? @"No Jolt results match the bundled catalog." : @"No matching places.";
    [self showResults:matches message:message];
}

- (NSInteger)tableView:(UITableView *)tableView numberOfRowsInSection:(NSInteger)section {
    return (NSInteger)self.results.count;
}

- (UITableViewCell *)tableView:(UITableView *)tableView cellForRowAtIndexPath:(NSIndexPath *)indexPath {
    UITableViewCell *cell = [tableView dequeueReusableCellWithIdentifier:@"Result"];
    if (!cell) cell = [[UITableViewCell alloc] initWithStyle:UITableViewCellStyleDefault reuseIdentifier:@"Result"];
    MKPointAnnotation *place = self.results[indexPath.row];
    UIListContentConfiguration *content = [UIListContentConfiguration subtitleCellConfiguration];
    content.text = place.title;
    content.secondaryText = place.subtitle;
    cell.contentConfiguration = content;
    return cell;
}

- (void)tableView:(UITableView *)tableView didSelectRowAtIndexPath:(NSIndexPath *)indexPath {
    [tableView deselectRowAtIndexPath:indexPath animated:YES];
    MKPointAnnotation *place = self.results[indexPath.row];
    [self showResults:@[] message:nil];
    [self.view layoutIfNeeded];
    [self.map setRegion:MKCoordinateRegionMakeWithDistance(place.coordinate, 550, 550) animated:NO];
    [self.map selectAnnotation:place animated:YES];
}

- (MKAnnotationView *)mapView:(MKMapView *)mapView viewForAnnotation:(id<MKAnnotation>)annotation {
    if (![annotation isKindOfClass:MKPointAnnotation.class]) return nil;
    MKMarkerAnnotationView *marker = (MKMarkerAnnotationView *)[mapView dequeueReusableAnnotationViewWithIdentifier:@"Place" forAnnotation:annotation];
    marker.canShowCallout = YES;
    return marker;
}

- (void)showLocationMessage:(NSString *)message {
    self.locateButton.enabled = YES;
    UIAlertController *alert = [UIAlertController alertControllerWithTitle:@"My Location" message:message preferredStyle:UIAlertControllerStyleAlert];
    [alert addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
    [self presentViewController:alert animated:YES completion:nil];
}

- (void)locate:(UIButton *)sender {
    [self.search resignFirstResponder];
    if (!self.locationManager) {
        self.locationManager = [CLLocationManager new];
        self.locationManager.desiredAccuracy = kCLLocationAccuracyHundredMeters;
        self.locationManager.delegate = self;
    }
    sender.enabled = NO;
    switch (self.locationManager.authorizationStatus) {
        case kCLAuthorizationStatusNotDetermined:
            self.awaitingAuthorization = YES;
            [self.locationManager requestWhenInUseAuthorization];
            break;
        case kCLAuthorizationStatusAuthorizedWhenInUse:
        case kCLAuthorizationStatusAuthorizedAlways:
            [self.locationManager requestLocation];
            break;
        default:
            [self showLocationMessage:@"Location access is unavailable. Check Location Services in Settings."];
    }
}

- (void)locationManagerDidChangeAuthorization:(CLLocationManager *)manager {
    if (!self.awaitingAuthorization || manager.authorizationStatus == kCLAuthorizationStatusNotDetermined) return;
    self.awaitingAuthorization = NO;
    if (manager.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse ||
        manager.authorizationStatus == kCLAuthorizationStatusAuthorizedAlways) [manager requestLocation];
    else [self showLocationMessage:@"Location access is unavailable. Check Location Services in Settings."];
}

- (void)locationManager:(CLLocationManager *)manager didUpdateLocations:(NSArray<CLLocation *> *)locations {
    CLLocation *location = locations.lastObject;
    if (!location || location.horizontalAccuracy < 0 || !CLLocationCoordinate2DIsValid(location.coordinate)) {
        [self showLocationMessage:@"Your location could not be determined."];
        return;
    }
    self.locateButton.enabled = YES;
    [self.map setRegion:MKCoordinateRegionMakeWithDistance(location.coordinate, 1200, 1200) animated:YES];
}

- (void)locationManager:(CLLocationManager *)manager didFailWithError:(NSError *)error {
    [self showLocationMessage:@"Your location could not be determined."];
}
@end

@interface DMAppDelegate : UIResponder <UIApplicationDelegate>
@property(nonatomic, strong) UIWindow *window;
@end

@implementation DMAppDelegate
- (BOOL)application:(UIApplication *)application didFinishLaunchingWithOptions:(NSDictionary *)options {
    self.window = [[UIWindow alloc] initWithFrame:UIScreen.mainScreen.bounds];
    self.window.rootViewController = [DMMapController new];
    [self.window makeKeyAndVisible];
    return YES;
}
@end

DATOM_EXPORT void datom_maps_run(void) {
    @autoreleasepool {
        char executable[] = "DatomMaps";
        char *arguments[] = {executable, NULL};
        UIApplicationMain(1, arguments, nil, NSStringFromClass(DMAppDelegate.class));
    }
}
