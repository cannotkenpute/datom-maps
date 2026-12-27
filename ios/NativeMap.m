// Compile with ARC and an iOS 15+ deployment target; link UIKit, MapKit,
// and CoreLocation. Copy places.json and search.edn into the main bundle.
#import <UIKit/UIKit.h>
#import <MapKit/MapKit.h>
#import <CoreLocation/CoreLocation.h>
#import <math.h>
#import <string.h>

// Register before run. Both directions borrow UTF-8 until return. Every event
// and its streamed render output run synchronously on the UIKit main thread.
#define DATOM_EXPORT __attribute__((visibility("default")))
extern void datom_maps_show_contributions(UIViewController *, NSString *) __attribute__((weak_import));
extern void datom_maps_show_wallet(UIViewController *) __attribute__((weak_import));
static void (*NavigationCallback)(const char *, const char *, const char *, const char *, const char *);
static NSMutableDictionary<NSString *, NSMutableArray<NSString *> *> *NavigationOutput;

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

DATOM_EXPORT void datom_maps_set_navigation(void (*callback)(const char *, const char *, const char *, const char *, const char *)) {
    if ([NSThread isMainThread]) NavigationCallback = callback;
}

DATOM_EXPORT void datom_maps_navigation_output(const char *kind, const char *value) {
    if (![NSThread isMainThread] || !NavigationOutput || !kind || !value) return;
    NSString *key = [NSString stringWithUTF8String:kind];
    NSString *text = [NSString stringWithUTF8String:value];
    if (!key || !text) return;
    if (!NavigationOutput[key]) NavigationOutput[key] = [NSMutableArray array];
    [NavigationOutput[key] addObject:text];
}

static NSString *Text(id value) {
    return [value isKindOfClass:NSString.class] ? value : nil;
}

static BOOL CoordinateValue(id value) {
    return [value isKindOfClass:NSNumber.class] &&
        CFGetTypeID((__bridge CFTypeRef)value) != CFBooleanGetTypeID() &&
        isfinite([value doubleValue]);
}

// Extract only the transport origin; Jolt authorizes it and decodes the raw path.
static NSString *HTTPSOrigin(NSURLComponents *url) {
    if (![url.scheme.lowercaseString isEqualToString:@"https"] || !url.host.length || url.user || url.password) return nil;
    NSURLComponents *origin = [NSURLComponents new];
    origin.scheme = @"https";
    origin.host = url.host.lowercaseString;
    if (url.port && url.port.integerValue != 443) origin.port = url.port;
    return origin.string;
}

// MapKit renders and handles gestures; the Jolt configuration supplies tile
// source and attribution. The URL session uses HTTP cache headers on disk.
@interface DMStreetTiles : MKTileOverlay
@property(nonatomic, strong) NSURLSession *tilesSession;
@end

@implementation DMStreetTiles
- (void)loadTileAtPath:(MKTileOverlayPath)path result:(void (^)(NSData *, NSError *))result {
    NSURL *url = [self URLForTilePath:path];
    if (!url) { result(nil, [NSError errorWithDomain:NSURLErrorDomain code:NSURLErrorBadURL userInfo:nil]); return; }
    [[self.tilesSession dataTaskWithURL:url completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSHTTPURLResponse *http = [response isKindOfClass:NSHTTPURLResponse.class] ? (NSHTTPURLResponse *)response : nil;
        if (!error && (http.statusCode != 200 || !data.length)) {
            error = [NSError errorWithDomain:NSURLErrorDomain code:NSURLErrorBadServerResponse userInfo:nil];
        }
        result(error ? nil : data, error);
    }] resume];
}
@end

@interface DMPlace : MKPointAnnotation
@property(nonatomic, copy) NSString *placeID;
@property(nonatomic, copy) NSDictionary *row;
@end
@implementation DMPlace
@end

@interface DMMapController : UIViewController <UISearchBarDelegate, UITableViewDataSource,
    UITableViewDelegate, MKMapViewDelegate, CLLocationManagerDelegate>
@property(nonatomic, strong) MKMapView *map;
@property(nonatomic, strong) UISearchBar *search;
@property(nonatomic, strong) UILabel *status;
@property(nonatomic, strong) UITableView *table;
@property(nonatomic, strong) UIButton *locateButton;
@property(nonatomic, copy) NSDictionary<NSString *, DMPlace *> *places;
@property(nonatomic, copy) NSArray<DMPlace *> *results;
@property(nonatomic, copy) NSSet<NSString *> *visibleIDs;
@property(nonatomic, copy) NSString *selectedID;
@property(nonatomic, strong) UILabel *detailText;
@property(nonatomic, strong) UIStackView *detail;
@property(nonatomic, strong) UIButton *shareButton;
@property(nonatomic, copy) NSDictionary<NSString *, UIButton *> *filterButtons;
@property(nonatomic, strong) NSMutableDictionary<NSString *, NSArray<NSString *> *> *filterOptions;
@property(nonatomic, strong) CLLocationManager *locationManager;
@property(nonatomic) BOOL awaitingAuthorization;
@property(nonatomic) BOOL fittedCatalog;
@property(nonatomic) BOOL rendering;
- (BOOL)openPlaceURL:(NSURL *)url;
- (NSDictionary *)dispatchEvent:(NSString *)type first:(NSString *)first second:(NSString *)second;
- (void)refreshFilterMenus:(NSDictionary *)snapshot;
@end

@implementation DMMapController

- (UIButton *)button:(NSString *)title action:(SEL)action {
    UIButton *button = [UIButton buttonWithType:UIButtonTypeSystem];
    [button setTitle:title forState:UIControlStateNormal];
    button.titleLabel.adjustsFontSizeToFitWidth = YES;
    button.titleLabel.minimumScaleFactor = 0.7;
    [button.heightAnchor constraintGreaterThanOrEqualToConstant:44].active = YES;
    if (action) [button addTarget:self action:action forControlEvents:UIControlEventTouchUpInside];
    return button;
}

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

    UIButton *account = [self button:@"Account" action:@selector(account:)];
    UIStackView *bottom = [[UIStackView alloc] initWithArrangedSubviews:@[self.locateButton, account]];
    bottom.distribution = UIStackViewDistributionFillEqually;

    self.filterOptions = [NSMutableDictionary dictionary];
    self.filterButtons = @{@"category": [self button:@"Category" action:NULL],
                           @"source": [self button:@"Source" action:NULL],
                           @"status": [self button:@"Status" action:NULL]};
    UIStackView *filters = [[UIStackView alloc] initWithArrangedSubviews:@[
        self.filterButtons[@"category"], self.filterButtons[@"source"], self.filterButtons[@"status"],
        [self button:@"Reset" action:@selector(reset:)]
    ]];
    filters.distribution = UIStackViewDistributionFillEqually;
    self.detailText = [UILabel new];
    self.detailText.numberOfLines = 5;
    self.detailText.font = [UIFont preferredFontForTextStyle:UIFontTextStyleFootnote];
    self.detailText.adjustsFontForContentSizeCategory = YES;
    self.shareButton = [self button:@"Share" action:@selector(share:)];
    UIStackView *detailActions = [[UIStackView alloc] initWithArrangedSubviews:@[
        self.shareButton, [self button:@"Contributions" action:@selector(contributions:)],
        [self button:@"Close" action:@selector(closePlace:)]
    ]];
    detailActions.distribution = UIStackViewDistributionFillEqually;
    self.detail = [[UIStackView alloc] initWithArrangedSubviews:@[self.detailText, detailActions]];
    self.detail.axis = UILayoutConstraintAxisVertical;
    self.detail.hidden = YES;

    UIStackView *stack = [[UIStackView alloc] initWithArrangedSubviews:@[
        self.search, filters, self.status, self.map, self.table, self.detail, bottom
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
    NSString *configured = Text([NSBundle.mainBundle objectForInfoDictionaryKey:@"DatomMapsWebOrigin"]);
    NSURLComponents *components = configured ? [NSURLComponents componentsWithString:configured] : nil;
    NSString *origin = (!components.path.length || [components.path isEqualToString:@"/"]) &&
        !components.query && !components.fragment ? HTTPSOrigin(components) : nil;
    NSDictionary *startup = [self dispatchEvent:@"start" first:origin second:nil];
    NSString *template = [startup[@"basemap-tile-template"] firstObject];
    NSString *agent = [startup[@"basemap-user-agent"] firstObject];
    NSString *credit = [startup[@"basemap-attribution"] firstObject];
    NSURL *creditURL = [NSURL URLWithString:[startup[@"basemap-attribution-url"] firstObject] ?: @""];
    if (template.length && agent.length && credit.length && creditURL.host.length) {
        NSURLSessionConfiguration *config = [NSURLSessionConfiguration defaultSessionConfiguration];
        config.HTTPAdditionalHeaders = @{@"User-Agent": agent};
        config.requestCachePolicy = NSURLRequestUseProtocolCachePolicy;
        NSTimeInterval timeout = [[startup[@"basemap-tile-timeout-seconds"] firstObject] doubleValue];
        if (timeout > 0) config.timeoutIntervalForRequest = timeout;
        NSUInteger memoryMB = MAX(0, [[startup[@"basemap-tile-cache-memory-mb"] firstObject] integerValue]);
        NSUInteger diskMB = MAX(0, [[startup[@"basemap-tile-cache-disk-mb"] firstObject] integerValue]);
        config.URLCache = [[NSURLCache alloc] initWithMemoryCapacity:memoryMB * 1024 * 1024
            diskCapacity:diskMB * 1024 * 1024 diskPath:@"datom-osm-tiles"];
        DMStreetTiles *tiles = [[DMStreetTiles alloc] initWithURLTemplate:template];
        tiles.tilesSession = [NSURLSession sessionWithConfiguration:config];
        NSInteger maxZoom = [[startup[@"basemap-tile-max-zoom"] firstObject] integerValue];
        tiles.maximumZ = maxZoom > 0 ? maxZoom : 19;
        tiles.canReplaceMapContent = YES;
        [self.map addOverlay:tiles level:MKOverlayLevelAboveLabels];
        UIButton *attribution = [self button:credit action:NULL];
        attribution.backgroundColor = UIColor.systemBackgroundColor;
        [attribution addAction:[UIAction actionWithHandler:^(__kindof UIAction *action) {
            [UIApplication.sharedApplication openURL:creditURL options:@{} completionHandler:nil];
        }] forControlEvents:UIControlEventTouchUpInside];
        [stack insertArrangedSubview:attribution atIndex:4];
    }
}

- (MKOverlayRenderer *)mapView:(MKMapView *)mapView rendererForOverlay:(id<MKOverlay>)overlay {
    if ([overlay isKindOfClass:MKTileOverlay.class])
        return [[MKTileOverlayRenderer alloc] initWithTileOverlay:(MKTileOverlay *)overlay];
    return [[MKOverlayRenderer alloc] initWithOverlay:overlay];
}

- (void)loadCatalog {
    NSURL *url = [NSBundle.mainBundle URLForResource:@"places" withExtension:@"json"];
    NSData *data = url ? [NSData dataWithContentsOfURL:url options:0 error:NULL] : nil;
    id catalog = data ? [NSJSONSerialization JSONObjectWithData:data options:0 error:NULL] : nil;
    NSMutableDictionary<NSString *, DMPlace *> *places = [NSMutableDictionary dictionary];
    if ([catalog isKindOfClass:NSArray.class]) {
        for (id item in catalog) {
            if (![item isKindOfClass:NSDictionary.class]) continue;
            NSDictionary *row = item;
            NSString *identifier = Text(row[@"id"]);
            if (!identifier.length || !identifier.UTF8String ||
                [identifier lengthOfBytesUsingEncoding:NSUTF8StringEncoding] != strlen(identifier.UTF8String) || places[identifier] ||
                !CoordinateValue(row[@"lat"]) || !CoordinateValue(row[@"lon"])) continue;
            CLLocationCoordinate2D coordinate = CLLocationCoordinate2DMake([row[@"lat"] doubleValue], [row[@"lon"] doubleValue]);
            if (!CLLocationCoordinate2DIsValid(coordinate)) continue;
            DMPlace *place = [DMPlace new];
            place.placeID = identifier;
            place.row = row;
            place.coordinate = coordinate;
            NSString *name = Text(row[@"name"]);
            place.title = name.length ? name : @"Unnamed place";
            place.subtitle = Text(row[@"address"]);
            places[identifier] = place;
            if (NavigationCallback) NavigationCallback("catalog-place", identifier.UTF8String,
                (Text(row[@"category_group"]) ?: @"").UTF8String,
                (Text(row[@"source"]) ?: @"").UTF8String,
                (Text(row[@"status"]) ?: @"").UTF8String);
        }
    }
    self.places = [places copy];
}

- (void)viewDidAppear:(BOOL)animated {
    [super viewDidAppear:animated];
    if (self.visibleIDs.count && !self.fittedCatalog && !self.selectedID) {
        [self.map showAnnotations:self.map.annotations animated:NO];
        self.fittedCatalog = YES;
    }
}

- (void)showResults:(NSArray<DMPlace *> *)results message:(NSString *)message {
    BOOL changed = ![self.results isEqualToArray:results];
    self.results = results;
    self.table.hidden = results.count == 0;
    if (changed) {
        [self.table reloadData];
        if (results.count) [self.table setContentOffset:CGPointZero animated:NO];
    }
    self.status.text = message;
    self.status.hidden = message.length == 0;
}

- (void)refreshFilterMenus:(NSDictionary *)snapshot {
    NSDictionary *labels = @{@"category": @"Category", @"source": @"Source", @"status": @"Status"};
    NSDictionary *display = @{@"open": @"Open", @"permanently_closed": @"Closed", @"unknown": @"Unknown",
                              @"overture": @"Overture", @"osm": @"OpenStreetMap"};
    __weak DMMapController *controller = self;
    for (NSString *field in self.filterButtons) {
        UIButton *button = self.filterButtons[field];
        NSArray *options = snapshot[[field stringByAppendingString:@"-option"]];
        if (options) self.filterOptions[field] = options;
        NSString *active = [snapshot[field] firstObject] ?: @"";
        NSString *title = active.length ? (display[active] ?: active) : labels[field];
        [button setTitle:title forState:UIControlStateNormal];
        button.accessibilityLabel = [NSString stringWithFormat:@"%@: %@", labels[field], active.length ? title : @"All"];
        button.enabled = self.filterOptions[field].count > 0;
        NSMutableArray<UIAction *> *actions = [NSMutableArray array];
        for (NSString *value in [@[@""] arrayByAddingObjectsFromArray:(self.filterOptions[field] ?: @[])]) {
            NSString *label = value.length ? (display[value] ?: value) : @"All";
            UIAction *action = [UIAction actionWithTitle:label image:nil identifier:nil handler:^(__kindof UIAction *item) {
                [controller.search resignFirstResponder];
                if ([field isEqualToString:@"category"] && value.length)
                    [controller dispatchEvent:@"category-search" first:value second:nil];
                else
                    [controller dispatchEvent:@"filter" first:field second:value];
            }];
            action.state = [active isEqualToString:value] ? UIMenuElementStateOn : UIMenuElementStateOff;
            [actions addObject:action];
        }
        button.menu = [UIMenu menuWithTitle:labels[field] children:actions];
        button.showsMenuAsPrimaryAction = YES;
    }
}

- (NSDictionary *)dispatchEvent:(NSString *)type first:(NSString *)first second:(NSString *)second {
    if (self.rendering || NavigationOutput) return @{};
    if (!NavigationCallback) {
        [self showResults:@[] message:@"Navigation unavailable: Jolt is not connected."];
        self.search.userInteractionEnabled = NO;
        return @{};
    }
    NavigationOutput = [NSMutableDictionary dictionary];
    NavigationCallback(type.UTF8String, (first ?: @"").UTF8String, (second ?: @"").UTF8String, "", "");
    NSDictionary *snapshot = NavigationOutput;
    NavigationOutput = nil;
    self.rendering = YES;
    NSDictionary *messages = @{@"search-unavailable": @"The bundled search index is unavailable.",
                                @"catalog-unavailable": @"No places could be loaded from places.json.",
                                @"no-matches": @"No matching places.",
                                @"catalog-mismatch": @"No search results match the bundled catalog.",
                                @"place-not-found": @"The linked place is not in the bundled catalog.",
                                @"invalid-link": @"This is not a valid Datom Maps place link.",
                                @"navigation-error": @"Jolt could not complete this navigation action."};
    NSString *status = [snapshot[@"status"] lastObject] ?: @"navigation-error";
    if (!snapshot[@"selected"] || [status isEqualToString:@"navigation-error"]) {
        self.status.text = messages[status] ?: messages[@"navigation-error"];
        self.status.hidden = NO;
        self.rendering = NO;
        return snapshot;
    }

    if ([type isEqualToString:@"start"] || [type isEqualToString:@"filter"] || [type isEqualToString:@"category-search"] ||
        [type isEqualToString:@"clear"] || [type isEqualToString:@"open-link"]) [self refreshFilterMenus:snapshot];
    NSString *query = [snapshot[@"query"] firstObject];
    if (query && ![self.search.text isEqualToString:query] && !self.search.searchTextField.markedTextRange) self.search.text = query;

    NSSet *pins = [NSSet setWithArray:snapshot[@"pin"] ?: @[]];
    BOOL pinsChanged = ![pins isEqualToSet:(self.visibleIDs ?: [NSSet set])];
    if (pinsChanged) {
        NSMutableArray *removed = [NSMutableArray array], *added = [NSMutableArray array];
        for (NSString *identifier in self.visibleIDs) if (![pins containsObject:identifier] && self.places[identifier]) [removed addObject:self.places[identifier]];
        for (NSString *identifier in pins) if (![self.visibleIDs containsObject:identifier] && self.places[identifier]) [added addObject:self.places[identifier]];
        [self.map removeAnnotations:removed];
        [self.map addAnnotations:added];
        self.visibleIDs = pins;
    }
    NSMutableArray *results = [NSMutableArray array];
    for (NSString *identifier in snapshot[@"result"]) if (self.places[identifier]) [results addObject:self.places[identifier]];
    [self showResults:results message:messages[status]];

    NSString *identifier = [snapshot[@"selected"] firstObject];
    DMPlace *place = identifier.length ? self.places[identifier] : nil;
    BOOL selectionChanged = ![(self.selectedID ?: @"") isEqualToString:(place.placeID ?: @"")];
    if (selectionChanged && self.selectedID) [self.map deselectAnnotation:self.places[self.selectedID] animated:NO];
    self.selectedID = place.placeID;
    self.detail.hidden = !place;
    if (place && selectionChanged) {
        NSMutableArray *lines = [NSMutableArray arrayWithObject:place.title];
        for (NSString *key in @[@"address", @"category_group", @"opening_hours", @"phone"]) {
            NSString *text = Text(place.row[key]);
            if (text.length) [lines addObject:text];
        }
        self.detailText.text = [lines componentsJoinedByString:@"\n"];
        [self.view layoutIfNeeded];
        [self.map setRegion:MKCoordinateRegionMakeWithDistance(place.coordinate, 550, 550) animated:NO];
        [self.map selectAnnotation:place animated:NO];
        self.fittedCatalog = YES;
    } else if (!place && pinsChanged && self.fittedCatalog && pins.count) {
        [self.map showAnnotations:self.map.annotations animated:YES];
    }
    self.rendering = NO;
    return snapshot;
}

- (void)mapView:(MKMapView *)mapView didSelectAnnotationView:(MKAnnotationView *)view {
    if (self.rendering) return;
    if ([view.annotation isKindOfClass:MKClusterAnnotation.class]) {
        MKClusterAnnotation *cluster = (MKClusterAnnotation *)view.annotation;
        MKMapRect rect = MKMapRectNull;
        for (id<MKAnnotation> member in cluster.memberAnnotations) {
            MKMapPoint point = MKMapPointForCoordinate(member.coordinate);
            rect = MKMapRectUnion(rect, MKMapRectMake(point.x, point.y, 0, 0));
        }
        if (!MKMapRectIsNull(rect))
            [mapView setVisibleMapRect:rect edgePadding:UIEdgeInsetsMake(80, 60, 80, 60) animated:YES];
        return;
    }
    if (![view.annotation isKindOfClass:DMPlace.class]) return;
    DMPlace *place = (DMPlace *)view.annotation;
    if (![self.selectedID isEqualToString:place.placeID])
        [self dispatchEvent:@"select-pin" first:place.placeID second:nil];
}

- (void)reset:(UIButton *)sender {
    [self.search resignFirstResponder];
    [self dispatchEvent:@"clear" first:nil second:nil];
}

- (void)closePlace:(UIButton *)sender {
    [self dispatchEvent:@"dismiss-place" first:nil second:nil];
}

- (void)showNotice:(NSString *)title message:(NSString *)message {
    UIAlertController *alert = [UIAlertController alertControllerWithTitle:title message:message preferredStyle:UIAlertControllerStyleAlert];
    [alert addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
    [self presentViewController:alert animated:YES completion:nil];
}

- (void)share:(UIButton *)sender {
    NSDictionary *snapshot = [self dispatchEvent:@"share" first:nil second:nil];
    NSString *link = [snapshot[@"share"] firstObject];
    NSURL *url = link ? [NSURL URLWithString:link] : nil;
    if (!url) {
        if (snapshot[@"share-unavailable"]) [self showNotice:@"Share unavailable" message:@"This build has no configured Datom Maps web origin."];
        return;
    }
    UIActivityViewController *sheet = [[UIActivityViewController alloc] initWithActivityItems:@[url] applicationActivities:nil];
    sheet.popoverPresentationController.sourceView = sender;
    sheet.popoverPresentationController.sourceRect = sender.bounds;
    [self presentViewController:sheet animated:YES completion:nil];
}

- (void)contributions:(UIButton *)sender {
    if (!self.selectedID) return;
    if (datom_maps_show_contributions) datom_maps_show_contributions(self, self.selectedID);
    else [self showNotice:@"Contributions unavailable" message:@"This build does not link the contributions adapter."];
}

- (void)account:(UIButton *)sender {
    [self.search resignFirstResponder];
    if (datom_maps_show_wallet) datom_maps_show_wallet(self);
    else [self showNotice:@"Account unavailable" message:@"This build does not link the wallet adapter."];
}

- (BOOL)openPlaceURL:(NSURL *)url {
    [self loadViewIfNeeded];
    NSURLComponents *components = [NSURLComponents componentsWithURL:url resolvingAgainstBaseURL:NO];
    NSString *origin = HTTPSOrigin(components);
    if (!origin && [components.scheme.lowercaseString isEqualToString:@"datom-maps"] &&
        !components.host.length && !components.user && !components.password && !components.port) origin = @"datom-maps:";
    NSDictionary *snapshot = [self dispatchEvent:@"open-link" first:origin second:components.percentEncodedPath];
    NSString *status = [snapshot[@"status"] lastObject];
    return snapshot[@"selected"] && ![@[@"invalid-link", @"navigation-error"] containsObject:(status ?: @"navigation-error")];
}

- (void)searchBar:(UISearchBar *)searchBar textDidChange:(NSString *)searchText {
    [self dispatchEvent:@"edit-query" first:searchText second:nil];
}

- (void)searchBarSearchButtonClicked:(UISearchBar *)searchBar {
    [searchBar resignFirstResponder];
    [self dispatchEvent:@"submit-search" first:nil second:nil];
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
    if (indexPath.row < (NSInteger)self.results.count)
        [self dispatchEvent:@"select-result" first:self.results[indexPath.row].placeID second:nil];
}

- (MKAnnotationView *)mapView:(MKMapView *)mapView viewForAnnotation:(id<MKAnnotation>)annotation {
    if (![annotation isKindOfClass:DMPlace.class] && ![annotation isKindOfClass:MKClusterAnnotation.class]) return nil;
    MKMarkerAnnotationView *marker = (MKMarkerAnnotationView *)[mapView dequeueReusableAnnotationViewWithIdentifier:@"Place" forAnnotation:annotation];
    marker.canShowCallout = NO;
    if ([annotation isKindOfClass:MKClusterAnnotation.class]) {
        MKClusterAnnotation *cluster = (MKClusterAnnotation *)annotation;
        marker.glyphText = [NSString stringWithFormat:@"%lu", (unsigned long)cluster.memberAnnotations.count];
        marker.markerTintColor = UIColor.systemBlueColor;
        marker.displayPriority = MKFeatureDisplayPriorityDefaultHigh;
        marker.clusteringIdentifier = nil;
    } else {
        marker.glyphText = nil;
        marker.markerTintColor = UIColor.systemRedColor;
        marker.clusteringIdentifier = @"datom-place";
    }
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
    NSURL *url = options[UIApplicationLaunchOptionsURLKey];
    if (url) [(DMMapController *)self.window.rootViewController openPlaceURL:url];
    return YES;
}

- (BOOL)application:(UIApplication *)application openURL:(NSURL *)url options:(NSDictionary *)options {
    return [(DMMapController *)self.window.rootViewController openPlaceURL:url];
}

- (BOOL)application:(UIApplication *)application continueUserActivity:(NSUserActivity *)activity
 restorationHandler:(void (^)(NSArray<id<UIUserActivityRestoring>> *))restorationHandler {
    if (![activity.activityType isEqualToString:NSUserActivityTypeBrowsingWeb] || !activity.webpageURL) return NO;
    return [(DMMapController *)self.window.rootViewController openPlaceURL:activity.webpageURL];
}
@end

DATOM_EXPORT void datom_maps_run(void) {
    @autoreleasepool {
        char executable[] = "DatomMaps";
        char *arguments[] = {executable, NULL};
        UIApplicationMain(1, arguments, nil, NSStringFromClass(DMAppDelegate.class));
    }
}
