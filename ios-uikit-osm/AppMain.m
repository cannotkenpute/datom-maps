#import <UIKit/UIKit.h>
#import <CoreLocation/CoreLocation.h>
#import <PhotosUI/PhotosUI.h>
#import <ImageIO/ImageIO.h>
#import <Security/Security.h>
#import <AuthenticationServices/AuthenticationServices.h>
#import <math.h>
#import <string.h>
#include <datom_mobile.h>
#import "OSMMapView.h"

#define DM_EXPORT __attribute__((visibility("default")))
static id DMController;
static NSMutableArray<NSString *> *DMLogLines;
static NSDateFormatter *DMLogFmt;
static int (*DMInitFn)(const char *, const char *, const char *) = NULL;
static int (*DMDispatchFn)(const char *) = NULL;
static const char *(*DMSnapshotFn)(void) = NULL;

static void DMLog(NSString *fmt, ...) {
  static dispatch_once_t once;
  dispatch_once(&once, ^{
    DMLogLines = [NSMutableArray new];
    DMLogFmt = [NSDateFormatter new];
    DMLogFmt.dateFormat = @"HH:mm:ss.SSS";
  });
  va_list ap;
  va_start(ap, fmt);
  NSString *msg = [[NSString alloc] initWithFormat:fmt arguments:ap];
  va_end(ap);
  NSString *line = [NSString stringWithFormat:@"[%@] %@", [DMLogFmt stringFromDate:[NSDate date]], msg];
  @synchronized (DMLogLines) {
    [DMLogLines addObject:line];
    if (DMLogLines.count > 400) [DMLogLines removeObjectAtIndex:0];
  }
  NSLog(@"%@", line);
}

static NSString *DMGetDebugLogs(void) {
  @synchronized (DMLogLines) {
    return DMLogLines.count ? [DMLogLines componentsJoinedByString:@"\n"] : @"(no logs yet)";
  }
}

DM_EXPORT void datom_mobile_log(const char *msg) {
  DMLog(@"%s", msg ? msg : "(null)");
}

static void DMUncaughtException(NSException *ex) {
  DMLog(@"UNCAUGHT EXCEPTION %@: %@\n%@", ex.name, ex.reason, ex.callStackSymbols);
}

DM_EXPORT void datom_mobile_register_handlers(
    int (*init_fn)(const char *, const char *, const char *),
    int (*dispatch_fn)(const char *),
    const char *(*snapshot_fn)(void)) {
  DMInitFn = init_fn;
  DMDispatchFn = dispatch_fn;
  DMSnapshotFn = snapshot_fn;
  DMLog(@"register_handlers init=%p dispatch=%p snapshot=%p", init_fn, dispatch_fn, snapshot_fn);
}

static NSDictionary *DMJSON(const char *s){if(!s)return @{};NSData*d=[NSData dataWithBytes:s length:strlen(s)];id v=[NSJSONSerialization JSONObjectWithData:d options:NSJSONReadingFragmentsAllowed error:nil];return [v isKindOfClass:NSDictionary.class]?v:@{};}
static NSString *DMStr(id v){return [v isKindOfClass:NSString.class]?v:@"";}
static void DMEvent(NSString*t,NSDictionary*f){
  DMLog(@"dispatch %@", t);
  if(!DMDispatchFn){DMLog(@"dispatch skipped: DMDispatchFn is NULL");return;}
  NSMutableDictionary*d=[@{@"type":t}mutableCopy];
  [d addEntriesFromDictionary:f?:@{}];
  NSData*b=[NSJSONSerialization dataWithJSONObject:d options:NSJSONWritingFragmentsAllowed error:nil];
  NSString*s=[[NSString alloc]initWithData:b encoding:NSUTF8StringEncoding];
  if(s){int rc=DMDispatchFn(s.UTF8String);if(rc!=0)DMLog(@"dispatch %@ returned rc=%d", t, rc);}
}

@class DMRoot;
@interface DMAppDelegate:UIResponder<UIApplicationDelegate>
@property(nonatomic,strong)UIWindow*window;@property(nonatomic,strong)DMRoot*root;
@end
@interface DMRoot:UIViewController<UISearchBarDelegate,CLLocationManagerDelegate,PHPickerViewControllerDelegate,ASWebAuthenticationPresentationContextProviding>
@property(nonatomic,strong)OSMMapView*map;@property(nonatomic,strong)UISearchBar*search;@property(nonatomic,strong)UIScrollView*cats;@property(nonatomic,strong)UIStackView*catStack;@property(nonatomic,strong)UIScrollView*resultsScroll;@property(nonatomic,strong)UIStackView*resultsStack;@property(nonatomic,strong)UIView*tabBar;@property(nonatomic,strong)UIView*sheet;@property(nonatomic,strong)UIStackView*sheetStack;@property(nonatomic,strong)CLLocationManager*location;@property(nonatomic,copy)NSDictionary*model;@property(nonatomic,copy)NSString*selectedID;@property(nonatomic)BOOL expanded;@property(nonatomic)BOOL localSettingsOpen;@property(nonatomic,strong)UILabel*logCopyStatus;@property(nonatomic,strong)ASWebAuthenticationSession*authSession;@property(nonatomic,strong)UIButton*profileBtn;@property(nonatomic,strong)UIStackView*settingsModalStack;@property(nonatomic,weak)UIViewController*settingsModalVC;@property(nonatomic)BOOL pickingProfilePhoto;@property(nonatomic,strong)NSCache<NSString*,UIImage*>*avatarCache;@property(nonatomic,strong)UILabel*toastLabel;@property(nonatomic)BOOL didPromptLocationOnLaunch;@property(nonatomic,copy)NSString*lastCatSig;@property(nonatomic,strong)NSMutableDictionary<NSString*,NSDictionary*>*livePlaces;@property(nonatomic)NSTimeInterval lastLocationApplyTime;@property(nonatomic)NSInteger placeTabIndex;@property(nonatomic)NSInteger draftRating;@property(nonatomic)BOOL measureMode;@property(nonatomic,strong)NSMutableArray<NSValue*>*measurePts;@property(nonatomic,strong)UIView*measureBar;@property(nonatomic,strong)UILabel*measureLabel;@property(nonatomic,strong)UIButton*placesPill;@property(nonatomic)NSInteger lastPlacesCount;@property(nonatomic,strong)UIView*dirPanel;@property(nonatomic,strong)UIStackView*dirStack;@property(nonatomic)CLLocationCoordinate2D routeDestCoord;@property(nonatomic,copy)NSString*routeDestName;@property(nonatomic,copy)NSString*routeMode;@property(nonatomic)BOOL hasDroppedPinSheet;@property(nonatomic)CLLocationCoordinate2D droppedCoord;@property(nonatomic,copy)NSString*droppedTitle;@property(nonatomic,copy)NSString*droppedSub;@property(nonatomic,weak)UIViewController*accountModalVC;@property(nonatomic,strong)UIStackView*accountModalStack;
- (void)render:(NSDictionary*)m;
- (void)openSettings:(id)x;
- (void)rebuildSettingsModal;
- (void)triggerStartupLocation;
@end

DM_EXPORT void view_model_updated(const char*j){
  DMLog(@"view_model_updated len=%lu", j ? (unsigned long)strlen(j) : 0UL);
  NSDictionary*m=DMJSON(j);
  dispatch_async(dispatch_get_main_queue(),^{[(DMRoot*)DMController render:m];});
}
DM_EXPORT void open_url(const char*u){NSString*s=u?[NSString stringWithUTF8String:u]:nil;if(s)dispatch_async(dispatch_get_main_queue(),^{[UIApplication.sharedApplication openURL:[NSURL URLWithString:s] options:@{} completionHandler:nil];});}
DM_EXPORT void share_text(const char*t){NSString*s=t?[NSString stringWithUTF8String:t]:@"";dispatch_async(dispatch_get_main_queue(),^{DMRoot*r=DMController;UIActivityViewController*a=[[UIActivityViewController alloc]initWithActivityItems:@[s] applicationActivities:nil];a.popoverPresentationController.sourceView=r.view;[r presentViewController:a animated:YES completion:nil];});}
DM_EXPORT void pick_photo(void){dispatch_async(dispatch_get_main_queue(),^{DMRoot*r=DMController;PHPickerConfiguration*c=[PHPickerConfiguration new];c.filter=PHPickerFilter.imagesFilter;c.selectionLimit=1;PHPickerViewController*p=[[PHPickerViewController alloc]initWithConfiguration:c];p.delegate=r;[r presentViewController:p animated:YES completion:nil];});}
DM_EXPORT void request_location(void){
  dispatch_async(dispatch_get_main_queue(),^{
    DMRoot*r=DMController;
    if(!r)return;
    if(!r.location){r.location=[CLLocationManager new];r.location.delegate=r;r.location.desiredAccuracy=kCLLocationAccuracyBest;r.location.distanceFilter=10;}
    CLAuthorizationStatus st=r.location.authorizationStatus;
    if(st==kCLAuthorizationStatusNotDetermined){
      [r.location requestWhenInUseAuthorization];
    } else if(st==kCLAuthorizationStatusAuthorizedWhenInUse||st==kCLAuthorizationStatusAuthorizedAlways){
      [r.location startUpdatingLocation];
    } else {
      DMLog(@"location permission denied/restricted (%d)", (int)st);
    }
  });
}

@implementation DMRoot
- (void)showToast:(NSString*)msg{
  if(!msg.length) return;
  dispatch_async(dispatch_get_main_queue(), ^{
    if(!self.toastLabel){
      UILabel *t = [UILabel new];
      t.font = [UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
      t.textColor = UIColor.whiteColor;
      t.backgroundColor = [UIColor colorWithWhite:0.12 alpha:0.9];
      t.textAlignment = NSTextAlignmentCenter;
      t.numberOfLines = 2;
      t.layer.cornerRadius = 16;
      t.clipsToBounds = YES;
      t.translatesAutoresizingMaskIntoConstraints = NO;
      t.alpha = 0;
      [self.view addSubview:t];
      UILayoutGuide *g = self.view.safeAreaLayoutGuide;
      [NSLayoutConstraint activateConstraints:@[
        [t.centerXAnchor constraintEqualToAnchor:self.view.centerXAnchor],
        [t.bottomAnchor constraintEqualToAnchor:self.tabBar.topAnchor constant:-14],
        [t.widthAnchor constraintLessThanOrEqualToAnchor:g.widthAnchor constant:-48],
        [t.heightAnchor constraintGreaterThanOrEqualToConstant:34]
      ]];
      self.toastLabel = t;
    }
    self.toastLabel.text = [NSString stringWithFormat:@"  %@  ", msg];
    [self.view bringSubviewToFront:self.toastLabel];
    [UIView animateWithDuration:0.18 animations:^{ self.toastLabel.alpha = 1.0; }];
    [NSObject cancelPreviousPerformRequestsWithTarget:self selector:@selector(hideToast) object:nil];
    [self performSelector:@selector(hideToast) withObject:nil afterDelay:3.0];
  });
}
- (void)hideToast{
  [UIView animateWithDuration:0.25 animations:^{ self.toastLabel.alpha = 0.0; }];
}
- (void)ensureLocationManager{
  if(!self.location){
    self.location = [CLLocationManager new];
    self.location.delegate = self;
    self.location.desiredAccuracy = kCLLocationAccuracyBest;
    self.location.distanceFilter = kCLDistanceFilterNone;
  }
}
- (void)hapticTap{
  NSDictionary *st = [self.model[@"settings"] isKindOfClass:NSDictionary.class] ? self.model[@"settings"] : @{};
  if(st[@"haptics"] && ![st[@"haptics"] boolValue]) return;
  UIImpactFeedbackGenerator *g = [[UIImpactFeedbackGenerator alloc] initWithStyle:UIImpactFeedbackStyleLight];
  [g impactOccurred];
}
- (UIButton*)button:(NSString*)title action:(SEL)sel{
  UIButton*b=[UIButton buttonWithType:UIButtonTypeSystem];
  [b setTitle:title forState:UIControlStateNormal];
  [b setTitleColor:UIColor.labelColor forState:UIControlStateNormal];
  b.titleLabel.font=[UIFont systemFontOfSize:15 weight:UIFontWeightSemibold];
  b.backgroundColor=UIColor.secondarySystemBackgroundColor;
  b.layer.cornerRadius=14;
  b.contentEdgeInsets=UIEdgeInsetsMake(10,14,10,14);
  if(sel)[b addTarget:self action:sel forControlEvents:UIControlEventTouchUpInside];
  return b;
}
- (UIButton*)primaryButton:(NSString*)title action:(SEL)sel color:(UIColor*)bg{
  UIButton *b = [self button:title action:sel];
  b.backgroundColor = bg ?: UIColor.systemBlueColor;
  [b setTitleColor:UIColor.whiteColor forState:UIControlStateNormal];
  return b;
}
- (UIView*)cardViewWithStack:(UIStackView * __autoreleasing *)outStack{
  UIView *card = [UIView new];
  card.backgroundColor = UIColor.secondarySystemBackgroundColor;
  card.layer.cornerRadius = 16;
  card.layer.borderWidth = 0.5;
  card.layer.borderColor = UIColor.separatorColor.CGColor;
  UIStackView *st = [UIStackView new];
  st.axis = UILayoutConstraintAxisVertical;
  st.spacing = 10;
  st.layoutMargins = UIEdgeInsetsMake(14,14,14,14);
  st.layoutMarginsRelativeArrangement = YES;
  st.translatesAutoresizingMaskIntoConstraints = NO;
  [card addSubview:st];
  [NSLayoutConstraint activateConstraints:@[
    [st.topAnchor constraintEqualToAnchor:card.topAnchor],
    [st.bottomAnchor constraintEqualToAnchor:card.bottomAnchor],
    [st.leadingAnchor constraintEqualToAnchor:card.leadingAnchor],
    [st.trailingAnchor constraintEqualToAnchor:card.trailingAnchor]
  ]];
  if(outStack) *outStack = st;
  return card;
}
- (UILabel*)pillLabel:(NSString*)text bg:(UIColor*)bg fg:(UIColor*)fg{
  UILabel *l = [self label:[NSString stringWithFormat:@"  %@  ", text] size:12 weight:UIFontWeightSemibold];
  l.backgroundColor = bg;
  l.textColor = fg;
  l.layer.cornerRadius = 10;
  l.clipsToBounds = YES;
  [l.heightAnchor constraintGreaterThanOrEqualToConstant:22].active = YES;
  return l;
}
- (UIImage*)avatarImageFromString:(NSString*)av{
  if(![av hasPrefix:@"data:image/"]) return nil;
  if(!self.avatarCache) self.avatarCache = [NSCache new];
  UIImage *cached = [self.avatarCache objectForKey:av];
  if(cached) return cached;
  NSRange r = [av rangeOfString:@"base64,"];
  if(r.location == NSNotFound) return nil;
  NSString *b64 = [av substringFromIndex:NSMaxRange(r)];
  NSData *d = [[NSData alloc] initWithBase64EncodedString:b64 options:NSDataBase64DecodingIgnoreUnknownCharacters];
  UIImage *img = d ? [UIImage imageWithData:d] : nil;
  if(img) [self.avatarCache setObject:img forKey:av];
  return img;
}
+ (NSDictionary<NSString*,NSString*>*)avatarPresets{
  return @{
    @"compass": @"safari.fill",
    @"globe": @"globe.americas.fill",
    @"mountain": @"mountain.2.fill",
    @"bolt": @"bolt.fill",
    @"leaf": @"leaf.fill",
    @"wallet": @"wallet.pass.fill"
  };
}
+ (UIColor*)presetColor:(NSString*)preset{
  if([preset isEqual:@"globe"]) return UIColor.systemTealColor;
  if([preset isEqual:@"mountain"]) return UIColor.systemIndigoColor;
  if([preset isEqual:@"bolt"]) return UIColor.systemOrangeColor;
  if([preset isEqual:@"leaf"]) return UIColor.systemGreenColor;
  if([preset isEqual:@"wallet"]) return UIColor.systemPurpleColor;
  return UIColor.systemBlueColor;
}
- (UIView*)avatarViewWithProfile:(NSDictionary*)profile connected:(BOOL)connected size:(CGFloat)size{
  UIView *v = [UIView new];
  v.translatesAutoresizingMaskIntoConstraints = NO;
  [v.widthAnchor constraintEqualToConstant:size].active = YES;
  [v.heightAnchor constraintEqualToConstant:size].active = YES;
  v.layer.cornerRadius = size / 2.0;
  v.clipsToBounds = YES;
  v.layer.borderWidth = 2.5;
  v.layer.borderColor = (connected ? UIColor.systemGreenColor : UIColor.systemBlueColor).CGColor;
  NSString *av = [profile isKindOfClass:NSDictionary.class] ? DMStr(profile[@"avatar"]) : @"";
  NSString *pname = [profile isKindOfClass:NSDictionary.class] ? DMStr(profile[@"name"]) : @"";
  UIImage *img = [self avatarImageFromString:av];
  if(img){
    UIImageView *iv = [[UIImageView alloc] initWithImage:img];
    iv.contentMode = UIViewContentModeScaleAspectFill;
    iv.translatesAutoresizingMaskIntoConstraints = NO;
    [v addSubview:iv];
    [NSLayoutConstraint activateConstraints:@[
      [iv.topAnchor constraintEqualToAnchor:v.topAnchor],[iv.bottomAnchor constraintEqualToAnchor:v.bottomAnchor],
      [iv.leadingAnchor constraintEqualToAnchor:v.leadingAnchor],[iv.trailingAnchor constraintEqualToAnchor:v.trailingAnchor]
    ]];
  } else if([av hasPrefix:@"preset:"]){
    NSString *key = [av substringFromIndex:7];
    NSString *sym = [DMRoot avatarPresets][key] ?: @"safari.fill";
    v.backgroundColor = [DMRoot presetColor:key];
    UIImageView *iv = [[UIImageView alloc] initWithImage:[UIImage systemImageNamed:sym]];
    iv.tintColor = UIColor.whiteColor;
    iv.contentMode = UIViewContentModeScaleAspectFit;
    iv.translatesAutoresizingMaskIntoConstraints = NO;
    [v addSubview:iv];
    [NSLayoutConstraint activateConstraints:@[
      [iv.centerXAnchor constraintEqualToAnchor:v.centerXAnchor],[iv.centerYAnchor constraintEqualToAnchor:v.centerYAnchor],
      [iv.widthAnchor constraintEqualToConstant:size*0.54],[iv.heightAnchor constraintEqualToConstant:size*0.54]
    ]];
  } else {
    v.backgroundColor = connected ? UIColor.systemGreenColor : UIColor.systemBlueColor;
    NSString *initial = pname.length ? [[pname substringToIndex:1] uppercaseString] : @"U";
    UILabel *l = [self label:initial size:size*0.42 weight:UIFontWeightBold];
    l.textColor = UIColor.whiteColor;
    l.textAlignment = NSTextAlignmentCenter;
    l.translatesAutoresizingMaskIntoConstraints = NO;
    [v addSubview:l];
    [NSLayoutConstraint activateConstraints:@[
      [l.centerXAnchor constraintEqualToAnchor:v.centerXAnchor],[l.centerYAnchor constraintEqualToAnchor:v.centerYAnchor]
    ]];
  }
  return v;
}
- (void)updateProfileButtonAppearance:(NSDictionary*)wallet{
  if(!self.profileBtn) return;
  NSDictionary *prof = [wallet[@"profile"] isKindOfClass:NSDictionary.class] ? wallet[@"profile"] : @{};
  BOOL connected = [DMStr(wallet[@"mode"]) isEqual:@"connected"] && DMStr(wallet[@"address"]).length > 0;
  NSString *av = DMStr(prof[@"avatar"]);
  NSString *pname = DMStr(prof[@"name"]);
  self.profileBtn.layer.borderWidth = 2.0;
  self.profileBtn.layer.borderColor = (connected ? UIColor.systemGreenColor : UIColor.whiteColor).CGColor;
  self.profileBtn.clipsToBounds = YES;
  self.profileBtn.imageView.contentMode = UIViewContentModeScaleAspectFill;
  UIImage *img = [self avatarImageFromString:av];
  if(img){
    [self.profileBtn setTitle:@"" forState:UIControlStateNormal];
    [self.profileBtn setImage:[img imageWithRenderingMode:UIImageRenderingModeAlwaysOriginal] forState:UIControlStateNormal];
    self.profileBtn.backgroundColor = UIColor.clearColor;
  } else if([av hasPrefix:@"preset:"]){
    NSString *key = [av substringFromIndex:7];
    NSString *sym = [DMRoot avatarPresets][key] ?: @"safari.fill";
    [self.profileBtn setTitle:@"" forState:UIControlStateNormal];
    [self.profileBtn setImage:[UIImage systemImageNamed:sym] forState:UIControlStateNormal];
    self.profileBtn.tintColor = UIColor.whiteColor;
    self.profileBtn.backgroundColor = [DMRoot presetColor:key];
  } else {
    [self.profileBtn setImage:nil forState:UIControlStateNormal];
    NSString *initial = pname.length ? [[pname substringToIndex:1] uppercaseString] : @"U";
    [self.profileBtn setTitle:initial forState:UIControlStateNormal];
    self.profileBtn.backgroundColor = connected ? UIColor.systemGreenColor : UIColor.systemBlueColor;
  }
}
- (UILabel*)label:(NSString*)text size:(CGFloat)s weight:(UIFontWeight)w{
  UILabel*l=[UILabel new];l.text=text;l.numberOfLines=0;l.font=[UIFont systemFontOfSize:s weight:w];return l;
}
- (void)viewDidLoad{
  [super viewDidLoad];
  DMLog(@"DMRoot viewDidLoad");
  DMController=self;
  self.view.backgroundColor=[UIColor colorWithRed:.91 green:.93 blue:.91 alpha:1];
  self.map=[OSMMapView new];
  self.map.translatesAutoresizingMaskIntoConstraints=NO;
  [self.view addSubview:self.map];
  __weak typeof(self) weakSelf = self;
  self.map.selectionHandler=^(NSString*i){
    NSDictionary *lp = weakSelf.livePlaces[i];
    if(lp) DMEvent(@"sync-places", @{@"places":@[lp], @"lat":@(weakSelf.map.centerCoordinate.latitude), @"lng":@(weakSelf.map.centerCoordinate.longitude), @"zoom":@(weakSelf.map.zoomLevel)});
    DMEvent(@"select-place",@{@"id":i});
  };
  self.map.cameraHandler=^(CLLocationCoordinate2D c, NSInteger z){
    [NSObject cancelPreviousPerformRequestsWithTarget:weakSelf selector:@selector(syncCameraNow) object:nil];
    [weakSelf performSelector:@selector(syncCameraNow) withObject:nil afterDelay:0.75];
  };
  self.map.mapTapHandler=^(CLLocationCoordinate2D c){
    [weakSelf handleMapTap:c];
  };

  self.search=[UISearchBar new];
  self.search.searchBarStyle=UISearchBarStyleMinimal;
  self.search.backgroundColor=UIColor.systemBackgroundColor;
  self.search.layer.cornerRadius=25;
  self.search.clipsToBounds=YES;
  self.search.placeholder=@"Search places worldwide";
  self.search.delegate=self;
  self.search.translatesAutoresizingMaskIntoConstraints=NO;
  [self.view addSubview:self.search];

  UIButton*settingsBtn=[self button:@"" action:@selector(openSettings:)];
  [settingsBtn setImage:[UIImage systemImageNamed:@"gearshape"] forState:UIControlStateNormal];
  settingsBtn.tintColor=UIColor.labelColor;
  settingsBtn.backgroundColor=UIColor.systemBackgroundColor;
  settingsBtn.layer.cornerRadius=22;
  settingsBtn.layer.shadowOpacity=.16;
  settingsBtn.layer.shadowRadius=6;
  settingsBtn.layer.shadowOffset=CGSizeMake(0,2);
  settingsBtn.contentEdgeInsets=UIEdgeInsetsZero;
  settingsBtn.translatesAutoresizingMaskIntoConstraints=NO;
  settingsBtn.accessibilityLabel=@"Settings";
  [self.view addSubview:settingsBtn];

  self.profileBtn=[self button:@"U" action:@selector(profile:)];
  self.profileBtn.translatesAutoresizingMaskIntoConstraints=NO;
  self.profileBtn.layer.cornerRadius=24;
  self.profileBtn.backgroundColor=UIColor.systemBlueColor;
  self.profileBtn.contentEdgeInsets=UIEdgeInsetsZero;
  [self.profileBtn setTitleColor:UIColor.whiteColor forState:UIControlStateNormal];
  [self.view addSubview:self.profileBtn];

  self.cats=[UIScrollView new];
  self.cats.showsHorizontalScrollIndicator=NO;
  self.cats.translatesAutoresizingMaskIntoConstraints=NO;
  [self.view addSubview:self.cats];
  self.catStack=[UIStackView new];
  self.catStack.axis=UILayoutConstraintAxisHorizontal;
  self.catStack.spacing=8;
  self.catStack.translatesAutoresizingMaskIntoConstraints=NO;
  [self.cats addSubview:self.catStack];

  self.resultsScroll=[UIScrollView new];
  self.resultsScroll.translatesAutoresizingMaskIntoConstraints=NO;
  self.resultsScroll.backgroundColor=UIColor.systemBackgroundColor;
  self.resultsScroll.layer.cornerRadius=16;
  self.resultsScroll.layer.shadowOpacity=.16;
  self.resultsScroll.layer.shadowRadius=10;
  self.resultsScroll.hidden=YES;
  [self.view addSubview:self.resultsScroll];
  self.resultsStack=[UIStackView new];
  self.resultsStack.axis=UILayoutConstraintAxisVertical;
  self.resultsStack.spacing=2;
  self.resultsStack.layoutMargins=UIEdgeInsetsMake(6,8,6,8);
  self.resultsStack.layoutMarginsRelativeArrangement=YES;
  self.resultsStack.translatesAutoresizingMaskIntoConstraints=NO;
  [self.resultsScroll addSubview:self.resultsStack];

  self.tabBar=[UIView new];
  self.tabBar.translatesAutoresizingMaskIntoConstraints=NO;
  self.tabBar.backgroundColor=UIColor.systemBackgroundColor;
  self.tabBar.layer.cornerRadius=24;
  self.tabBar.layer.shadowOpacity=.16;
  self.tabBar.layer.shadowRadius=10;
  self.tabBar.layer.shadowOffset=CGSizeMake(0,3);
  [self.view addSubview:self.tabBar];
  UIStackView*tabs=[UIStackView new];
  tabs.axis=UILayoutConstraintAxisHorizontal;
  tabs.distribution=UIStackViewDistributionFillEqually;
  tabs.spacing=6;
  tabs.translatesAutoresizingMaskIntoConstraints=NO;
  [self.tabBar addSubview:tabs];
  NSArray*titles=@[@"Explore",@"You",@"Contribute"];
  NSArray*icons=@[@"map",@"person.circle",@"plus.circle"];
  for(int i=0;i<3;i++){
    UIButton*b=[self button:titles[i] action:@selector(tab:)];
    [b setImage:[UIImage systemImageNamed:icons[i]] forState:UIControlStateNormal];
    b.titleLabel.font=[UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
    b.titleLabel.adjustsFontSizeToFitWidth=YES;
    b.titleLabel.minimumScaleFactor=0.75;
    b.contentEdgeInsets=UIEdgeInsetsMake(6,8,6,8);
    b.imageEdgeInsets=UIEdgeInsetsMake(0,0,0,5);
    b.layer.cornerRadius=18;
    b.tag=i;
    [tabs addArrangedSubview:b];
  }

  self.sheet=[UIView new];
  self.sheet.translatesAutoresizingMaskIntoConstraints=NO;
  self.sheet.backgroundColor=UIColor.systemBackgroundColor;
  self.sheet.layer.cornerRadius=22;
  self.sheet.layer.maskedCorners=kCALayerMinXMinYCorner|kCALayerMaxXMinYCorner;
  self.sheet.layer.shadowOpacity=.15;
  self.sheet.layer.shadowRadius=12;
  self.sheet.hidden=YES;
  [self.view addSubview:self.sheet];
  UIView*grab=[UIView new];
  grab.translatesAutoresizingMaskIntoConstraints=NO;
  grab.backgroundColor=UIColor.tertiaryLabelColor;
  grab.layer.cornerRadius=3;
  [self.sheet addSubview:grab];
  UIScrollView*scroll=[UIScrollView new];
  scroll.translatesAutoresizingMaskIntoConstraints=NO;
  [self.sheet addSubview:scroll];
  self.sheetStack=[UIStackView new];
  self.sheetStack.axis=UILayoutConstraintAxisVertical;
  self.sheetStack.spacing=13;
  self.sheetStack.layoutMargins=UIEdgeInsetsMake(8,18,22,18);
  self.sheetStack.layoutMarginsRelativeArrangement=YES;
  self.sheetStack.translatesAutoresizingMaskIntoConstraints=NO;
  [scroll addSubview:self.sheetStack];
  [NSLayoutConstraint activateConstraints:@[
    [scroll.topAnchor constraintEqualToAnchor:grab.bottomAnchor constant:8],
    [scroll.leadingAnchor constraintEqualToAnchor:self.sheet.leadingAnchor],
    [scroll.trailingAnchor constraintEqualToAnchor:self.sheet.trailingAnchor],
    [scroll.bottomAnchor constraintEqualToAnchor:self.sheet.bottomAnchor],
    [self.sheetStack.topAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.topAnchor],
    [self.sheetStack.bottomAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.bottomAnchor],
    [self.sheetStack.leadingAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.leadingAnchor],
    [self.sheetStack.trailingAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.trailingAnchor],
    [self.sheetStack.widthAnchor constraintEqualToAnchor:scroll.frameLayoutGuide.widthAnchor],
    [grab.topAnchor constraintEqualToAnchor:self.sheet.topAnchor constant:9],
    [grab.centerXAnchor constraintEqualToAnchor:self.sheet.centerXAnchor],
    [grab.widthAnchor constraintEqualToConstant:38],
    [grab.heightAnchor constraintEqualToConstant:5],
    [self.sheet.heightAnchor constraintGreaterThanOrEqualToConstant:300],
    [self.sheet.heightAnchor constraintLessThanOrEqualToAnchor:self.view.heightAnchor multiplier:0.65]
  ]];
  NSLayoutConstraint *rsH = [self.resultsScroll.heightAnchor constraintEqualToAnchor:self.resultsStack.heightAnchor];
  rsH.priority = UILayoutPriorityDefaultLow;
  rsH.active = YES;
  NSLayoutConstraint *scH = [scroll.heightAnchor constraintEqualToAnchor:self.sheetStack.heightAnchor];
  scH.priority = UILayoutPriorityDefaultLow;
  scH.active = YES;
  UIPanGestureRecognizer*pan=[[UIPanGestureRecognizer alloc]initWithTarget:self action:@selector(dragSheet:)];
  [self.sheet addGestureRecognizer:pan];

  UIButton *layersBtn=[self button:@"" action:@selector(openLayersPicker:)], *measureBtn=[self button:@"" action:@selector(toggleMeasureMode:)];
  UIButton *zIn=[self button:@"" action:@selector(zoomIn:)], *zOut=[self button:@"" action:@selector(zoomOut:)], *zLoc=[self button:@"" action:@selector(recenter:)];
  [layersBtn setImage:[UIImage systemImageNamed:@"square.3.layers.3d"] forState:UIControlStateNormal];
  [measureBtn setImage:[UIImage systemImageNamed:@"ruler"] forState:UIControlStateNormal];
  [zIn setImage:[UIImage systemImageNamed:@"plus"] forState:UIControlStateNormal];
  [zOut setImage:[UIImage systemImageNamed:@"minus"] forState:UIControlStateNormal];
  [zLoc setImage:[UIImage systemImageNamed:@"location.fill"] forState:UIControlStateNormal];
  for(UIButton *zb in @[layersBtn,measureBtn,zIn,zOut,zLoc]){
    zb.backgroundColor=UIColor.systemBackgroundColor;
    zb.tintColor=(zb == zLoc) ? UIColor.systemBlueColor : UIColor.labelColor;
    zb.contentEdgeInsets=UIEdgeInsetsZero;
    zb.layer.cornerRadius=22;
    zb.layer.shadowOpacity=.16;
    zb.layer.shadowRadius=6;
    zb.layer.shadowOffset=CGSizeMake(0,2);
    [zb.widthAnchor constraintEqualToConstant:44].active=YES;
    [zb.heightAnchor constraintEqualToConstant:44].active=YES;
  }
  UIStackView*zoom=[[UIStackView alloc]initWithArrangedSubviews:@[layersBtn,measureBtn,zIn,zOut,zLoc]];
  zoom.axis=UILayoutConstraintAxisVertical;zoom.spacing=8;zoom.translatesAutoresizingMaskIntoConstraints=NO;
  [self.view addSubview:zoom];

  self.placesPill=[self button:@"Loading places…" action:@selector(placesPillTapped:)];
  self.placesPill.translatesAutoresizingMaskIntoConstraints=NO;
  self.placesPill.backgroundColor=[UIColor.systemBackgroundColor colorWithAlphaComponent:0.94];
  self.placesPill.titleLabel.font=[UIFont systemFontOfSize:12 weight:UIFontWeightSemibold];
  self.placesPill.titleLabel.lineBreakMode=NSLineBreakByTruncatingTail;
  self.placesPill.contentEdgeInsets=UIEdgeInsetsMake(6,12,6,12);
  self.placesPill.layer.cornerRadius=16;
  self.placesPill.layer.shadowOpacity=.15;
  self.placesPill.layer.shadowRadius=6;
  self.placesPill.layer.shadowOffset=CGSizeMake(0,2);
  [self.view insertSubview:self.placesPill belowSubview:self.resultsScroll];

  self.measureBar=[UIView new];
  self.measureBar.translatesAutoresizingMaskIntoConstraints=NO;
  self.measureBar.backgroundColor=[UIColor colorWithWhite:0.12 alpha:0.94];
  self.measureBar.layer.cornerRadius=20;
  self.measureBar.hidden=YES;
  UIStackView *mRow=[UIStackView new];
  mRow.axis=UILayoutConstraintAxisHorizontal; mRow.alignment=UIStackViewAlignmentCenter; mRow.spacing=8;
  mRow.layoutMargins=UIEdgeInsetsMake(6,12,6,8); mRow.layoutMarginsRelativeArrangement=YES;
  mRow.translatesAutoresizingMaskIntoConstraints=NO;
  self.measureLabel=[self label:@"Tap map to measure" size:13 weight:UIFontWeightSemibold];
  self.measureLabel.textColor=UIColor.whiteColor;
  UIButton *mClr=[self button:@"Clear" action:@selector(clearMeasure:)];
  mClr.contentEdgeInsets=UIEdgeInsetsMake(4,10,4,10); mClr.titleLabel.font=[UIFont systemFontOfSize:12 weight:UIFontWeightSemibold];
  UIButton *mDone=[self primaryButton:@"Done" action:@selector(toggleMeasureMode:) color:UIColor.systemBlueColor];
  mDone.contentEdgeInsets=UIEdgeInsetsMake(4,10,4,10); mDone.titleLabel.font=[UIFont systemFontOfSize:12 weight:UIFontWeightSemibold];
  [mRow addArrangedSubview:self.measureLabel]; [mRow addArrangedSubview:mClr]; [mRow addArrangedSubview:mDone];
  [self.measureBar addSubview:mRow];
  [NSLayoutConstraint activateConstraints:@[
    [mRow.topAnchor constraintEqualToAnchor:self.measureBar.topAnchor],[mRow.bottomAnchor constraintEqualToAnchor:self.measureBar.bottomAnchor],
    [mRow.leadingAnchor constraintEqualToAnchor:self.measureBar.leadingAnchor],[mRow.trailingAnchor constraintEqualToAnchor:self.measureBar.trailingAnchor]
  ]];
  [self.view addSubview:self.measureBar];

  self.dirPanel=[UIView new];
  self.dirPanel.translatesAutoresizingMaskIntoConstraints=NO;
  self.dirPanel.backgroundColor=UIColor.systemBackgroundColor;
  self.dirPanel.layer.cornerRadius=18;
  self.dirPanel.layer.shadowOpacity=.22;
  self.dirPanel.layer.shadowRadius=12;
  self.dirPanel.hidden=YES;
  UIScrollView *dirScroll=[UIScrollView new]; dirScroll.translatesAutoresizingMaskIntoConstraints=NO;
  self.dirStack=[UIStackView new]; self.dirStack.axis=UILayoutConstraintAxisVertical; self.dirStack.spacing=8;
  self.dirStack.layoutMargins=UIEdgeInsetsMake(12,14,12,14); self.dirStack.layoutMarginsRelativeArrangement=YES;
  self.dirStack.translatesAutoresizingMaskIntoConstraints=NO;
  [self.dirPanel addSubview:dirScroll]; [dirScroll addSubview:self.dirStack];
  [NSLayoutConstraint activateConstraints:@[
    [dirScroll.topAnchor constraintEqualToAnchor:self.dirPanel.topAnchor],[dirScroll.bottomAnchor constraintEqualToAnchor:self.dirPanel.bottomAnchor],
    [dirScroll.leadingAnchor constraintEqualToAnchor:self.dirPanel.leadingAnchor],[dirScroll.trailingAnchor constraintEqualToAnchor:self.dirPanel.trailingAnchor],
    [self.dirStack.topAnchor constraintEqualToAnchor:dirScroll.contentLayoutGuide.topAnchor],[self.dirStack.bottomAnchor constraintEqualToAnchor:dirScroll.contentLayoutGuide.bottomAnchor],
    [self.dirStack.leadingAnchor constraintEqualToAnchor:dirScroll.contentLayoutGuide.leadingAnchor],[self.dirStack.trailingAnchor constraintEqualToAnchor:dirScroll.contentLayoutGuide.trailingAnchor],
    [self.dirStack.widthAnchor constraintEqualToAnchor:dirScroll.frameLayoutGuide.widthAnchor]
  ]];
  NSLayoutConstraint *dh=[dirScroll.heightAnchor constraintEqualToAnchor:self.dirStack.heightAnchor]; dh.priority=UILayoutPriorityDefaultLow; dh.active=YES;
  [self.view addSubview:self.dirPanel];
  UILayoutGuide*safe=self.view.safeAreaLayoutGuide;
  [NSLayoutConstraint activateConstraints:@[
    [self.map.topAnchor constraintEqualToAnchor:self.view.topAnchor],
    [self.map.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor],
    [self.map.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor],
    [self.map.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor],
    [self.search.topAnchor constraintEqualToAnchor:safe.topAnchor constant:8],
    [self.search.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:14],
    [self.search.trailingAnchor constraintEqualToAnchor:settingsBtn.leadingAnchor constant:-8],
    [self.search.heightAnchor constraintEqualToConstant:52],
    [settingsBtn.centerYAnchor constraintEqualToAnchor:self.search.centerYAnchor],
    [settingsBtn.trailingAnchor constraintEqualToAnchor:self.profileBtn.leadingAnchor constant:-8],
    [settingsBtn.widthAnchor constraintEqualToConstant:44],
    [settingsBtn.heightAnchor constraintEqualToConstant:44],
    [self.profileBtn.centerYAnchor constraintEqualToAnchor:self.search.centerYAnchor],
    [self.profileBtn.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-14],
    [self.profileBtn.widthAnchor constraintEqualToConstant:48],
    [self.profileBtn.heightAnchor constraintEqualToConstant:48],
    [self.cats.topAnchor constraintEqualToAnchor:self.search.bottomAnchor constant:7],
    [self.cats.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor],
    [self.cats.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor],
    [self.cats.heightAnchor constraintEqualToConstant:43],
    [self.catStack.topAnchor constraintEqualToAnchor:self.cats.contentLayoutGuide.topAnchor],
    [self.catStack.bottomAnchor constraintEqualToAnchor:self.cats.contentLayoutGuide.bottomAnchor],
    [self.catStack.leadingAnchor constraintEqualToAnchor:self.cats.contentLayoutGuide.leadingAnchor constant:14],
    [self.catStack.trailingAnchor constraintEqualToAnchor:self.cats.contentLayoutGuide.trailingAnchor constant:-14],
    [self.catStack.heightAnchor constraintEqualToAnchor:self.cats.frameLayoutGuide.heightAnchor],
    [self.resultsScroll.topAnchor constraintEqualToAnchor:self.cats.bottomAnchor constant:6],
    [self.resultsScroll.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:14],
    [self.resultsScroll.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-14],
    [self.resultsScroll.heightAnchor constraintLessThanOrEqualToConstant:260],
    [self.resultsStack.topAnchor constraintEqualToAnchor:self.resultsScroll.contentLayoutGuide.topAnchor],
    [self.resultsStack.bottomAnchor constraintEqualToAnchor:self.resultsScroll.contentLayoutGuide.bottomAnchor],
    [self.resultsStack.leadingAnchor constraintEqualToAnchor:self.resultsScroll.contentLayoutGuide.leadingAnchor],
    [self.resultsStack.trailingAnchor constraintEqualToAnchor:self.resultsScroll.contentLayoutGuide.trailingAnchor],
    [self.resultsStack.widthAnchor constraintEqualToAnchor:self.resultsScroll.frameLayoutGuide.widthAnchor],
    [self.tabBar.bottomAnchor constraintEqualToAnchor:safe.bottomAnchor constant:-8],
    [self.tabBar.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:12],
    [self.tabBar.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-12],
    [self.tabBar.heightAnchor constraintEqualToConstant:58],
    [tabs.topAnchor constraintEqualToAnchor:self.tabBar.topAnchor constant:4],
    [tabs.bottomAnchor constraintEqualToAnchor:self.tabBar.bottomAnchor constant:-4],
    [tabs.leadingAnchor constraintEqualToAnchor:self.tabBar.leadingAnchor constant:5],
    [tabs.trailingAnchor constraintEqualToAnchor:self.tabBar.trailingAnchor constant:-5],
    [zoom.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-14],
    [zoom.bottomAnchor constraintEqualToAnchor:self.tabBar.topAnchor constant:-16],
    [zoom.widthAnchor constraintEqualToConstant:46],
    [self.placesPill.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:12],
    [self.placesPill.trailingAnchor constraintLessThanOrEqualToAnchor:zoom.leadingAnchor constant:-10],
    [self.placesPill.bottomAnchor constraintEqualToAnchor:self.tabBar.topAnchor constant:-10],
    [self.measureBar.topAnchor constraintEqualToAnchor:self.cats.bottomAnchor constant:8],
    [self.measureBar.centerXAnchor constraintEqualToAnchor:self.view.centerXAnchor],
    [self.dirPanel.topAnchor constraintEqualToAnchor:safe.topAnchor constant:8],
    [self.dirPanel.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor constant:12],
    [self.dirPanel.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor constant:-12],
    [self.dirPanel.heightAnchor constraintLessThanOrEqualToAnchor:self.view.heightAnchor multiplier:0.42],
    [self.sheet.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor],
    [self.sheet.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor],
    [self.sheet.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor]
  ]];
  [self ensureLocationManager];
}
- (void)viewDidAppear:(BOOL)a{
  [super viewDidAppear:a];
  DMLog(@"DMRoot viewDidAppear model=%s snapshot=%s", self.model?"set":"nil", DMSnapshotFn?"set":"nil");
  if(!self.didPromptLocationOnLaunch){
    [self triggerStartupLocation];
  }
}
- (void)triggerStartupLocation{
  if(self.didPromptLocationOnLaunch) return;
  if(UIApplication.sharedApplication.applicationState != UIApplicationStateActive) return;
  self.didPromptLocationOnLaunch = YES;
  [self ensureLocationManager];
  CLAuthorizationStatus st = self.location.authorizationStatus;
  DMLog(@"triggerStartupLocation auth=%d", (int)st);
  if(st == kCLAuthorizationStatusNotDetermined){
    [self showToast:@"Requesting location permission…"];
    [self.location requestWhenInUseAuthorization];
  } else if(st == kCLAuthorizationStatusAuthorizedWhenInUse || st == kCLAuthorizationStatusAuthorizedAlways){
    [self.location startUpdatingLocation];
    [self.location requestLocation];
  } else {
    [self triggerLocationRequest];
  }
}
- (void)queryGlobal:(NSString*)q{
  if(!self.livePlaces) self.livePlaces = [NSMutableDictionary new];
  CLLocationCoordinate2D c=self.map.centerCoordinate; double span=fmax(0.01,180.0/pow(2.0,MAX(1,self.map.zoomLevel-1)));
  double s=fmax(-85.0,c.latitude-span), n=fmin(85.0,c.latitude+span), w=fmax(-180.0,c.longitude-span), e=fmin(180.0,c.longitude+span);
  NSString *bbox=[NSString stringWithFormat:@"%.4f,%.4f,%.4f,%.4f",s,w,n,e];
  NSURLComponents *parts=[NSURLComponents componentsWithString:@"https://68.183.229.229:8791/datoms/query"];
  NSMutableArray *items=[NSMutableArray arrayWithObjects:[NSURLQueryItem queryItemWithName:@"bbox" value:bbox],[NSURLQueryItem queryItemWithName:@"limit" value:@"250"],nil];
  if(q.length)[items addObject:[NSURLQueryItem queryItemWithName:@"q" value:q]];
  parts.queryItems=items;
  [[NSURLSession.sharedSession dataTaskWithURL:parts.URL completionHandler:^(NSData*d,NSURLResponse*r,NSError*err){
    if(err||!d)return;
    id obj=[NSJSONSerialization JSONObjectWithData:d options:0 error:nil];
    NSArray *places=[obj isKindOfClass:NSArray.class]?obj:([obj isKindOfClass:NSDictionary.class]?obj[@"places"]?:obj[@"results"]:nil);
    if(![places isKindOfClass:NSArray.class]||!places.count)return;
    NSMutableArray *markers=[NSMutableArray arrayWithCapacity:places.count];
    NSMutableDictionary *byId=[NSMutableDictionary dictionaryWithCapacity:places.count];
    for(NSDictionary *p in places){
      if(![p isKindOfClass:NSDictionary.class])continue;
      NSString *pid=DMStr(p[@"id"]);
      if(!pid.length)continue;
      id lat=p[@"lat"], lng=p[@"lng"]?:p[@"lon"];
      if(!lat||!lng)continue;
      byId[pid]=p;
      [markers addObject:@{@"id":pid,@"lat":lat,@"lng":lng,@"name":DMStr(p[@"name"])}];
    }
    dispatch_async(dispatch_get_main_queue(),^{
      [self.livePlaces addEntriesFromDictionary:byId];
      self.lastPlacesCount = (NSInteger)markers.count;
      if(markers.count) self.map.markers = markers;
      NSString *pillTitle = (markers.count == 0 && self.map.zoomLevel >= 10)
        ? @"0 places here · Tap to populate"
        : [NSString stringWithFormat:@"%lu places in view", (unsigned long)markers.count];
      [self.placesPill setTitle:pillTitle forState:UIControlStateNormal];
    });
  }] resume];
}
- (NSString*)formatDistanceMeters:(double)dm{
  NSDictionary *st = [self.model[@"settings"] isKindOfClass:NSDictionary.class] ? self.model[@"settings"] : @{};
  BOOL useKm = [DMStr(st[@"distance_unit"]) isEqual:@"km"];
  if(useKm) return dm >= 1000.0 ? [NSString stringWithFormat:@"%.2f km", dm/1000.0] : [NSString stringWithFormat:@"%.0f m", dm];
  return [NSString stringWithFormat:@"%.2f mi", dm/1609.344];
}
- (void)placesPillTapped:(id)x{
  [self hapticTap];
  if(self.lastPlacesCount == 0 && self.map.zoomLevel >= 10){
    [self showToast:@"Populating 50 mi radius on datom.maps…"];
    UIButton *fake = [self button:@"Contribute 50 mi" action:nil];
    [self contributeRadius:fake];
  } else {
    [self showToast:@"Refreshing places…"];
    [self queryGlobal:@""];
  }
}
- (void)openLayersPicker:(id)x{
  [self hapticTap];
  UIAlertController *ac = [UIAlertController alertControllerWithTitle:@"Map Type & Style" message:nil preferredStyle:UIAlertControllerStyleActionSheet];
  NSArray *opts = @[@[@"Default (OSM)",@"standard"],@[@"Satellite",@"satellite"],@[@"Terrain",@"terrain"],@[@"Humanitarian (HOT)",@"humanitarian"],@[@"Cycle Map",@"cycle"]];
  for(NSArray *o in opts){
    NSString *title = o[0], *val = o[1];
    BOOL cur = [val isEqualToString:(self.map.mapLayer ?: @"standard")];
    [ac addAction:[UIAlertAction actionWithTitle:(cur ? [title stringByAppendingString:@" ✓"] : title) style:UIAlertActionStyleDefault handler:^(UIAlertAction *a){
      self.map.mapLayer = val;
      if([@[@"standard",@"humanitarian",@"cycle"] containsObject:val]) DMEvent(@"map-layer",@{@"value":val});
    }]];
  }
  [ac addAction:[UIAlertAction actionWithTitle:(self.map.darkMap ? @"Dark Map ✓" : @"Dark Map") style:UIAlertActionStyleDefault handler:^(UIAlertAction *a){
    self.map.darkMap = !self.map.darkMap;
  }]];
  [ac addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
  ac.popoverPresentationController.sourceView = self.view;
  [self presentViewController:ac animated:YES completion:nil];
}
- (void)toggleMeasureMode:(id)x{
  [self hapticTap];
  self.measureMode = !self.measureMode;
  self.measureBar.hidden = !self.measureMode;
  if(!self.measureMode) [self clearMeasure:nil];
  else [self showToast:@"Tap anywhere on the map to measure distance"];
}
- (void)clearMeasure:(id)x{
  [self.measurePts removeAllObjects];
  [self.map setMeasureCoordinates:@[]];
  self.measureLabel.text = @"Tap map to measure";
}
- (void)handleMapTap:(CLLocationCoordinate2D)c{
  if(self.measureMode){
    if(!self.measurePts) self.measurePts = [NSMutableArray new];
    [self.measurePts addObject:[NSValue valueWithCGPoint:CGPointMake(c.latitude, c.longitude)]];
    [self.map setMeasureCoordinates:self.measurePts];
    double total = 0;
    for(NSUInteger i=1; i<self.measurePts.count; i++){
      CGPoint p0 = [self.measurePts[i-1] CGPointValue], p1 = [self.measurePts[i] CGPointValue];
      CLLocation *l0 = [[CLLocation alloc] initWithLatitude:p0.x longitude:p0.y];
      CLLocation *l1 = [[CLLocation alloc] initWithLatitude:p1.x longitude:p1.y];
      total += [l0 distanceFromLocation:l1];
    }
    self.measureLabel.text = self.measurePts.count > 1 ? [NSString stringWithFormat:@"Total: %@", [self formatDistanceMeters:total]] : @"Tap next point…";
    return;
  }
  [self hapticTap];
  self.droppedCoord = c;
  self.droppedTitle = @"Dropped Pin";
  self.droppedSub = [NSString stringWithFormat:@"%.5f, %.5f", c.latitude, c.longitude];
  self.hasDroppedPinSheet = YES;
  [self.map setDroppedPin:c visible:YES];
  [self render:self.model ?: @{}];
  NSURL *u = [NSURL URLWithString:[NSString stringWithFormat:@"https://nominatim.openstreetmap.org/reverse?format=json&lat=%.6f&lon=%.6f", c.latitude, c.longitude]];
  NSMutableURLRequest *req = [NSMutableURLRequest requestWithURL:u];
  [req setValue:@"DatomMaps/1.0 (iOS)" forHTTPHeaderField:@"User-Agent"];
  [[NSURLSession.sharedSession dataTaskWithRequest:req completionHandler:^(NSData *d, NSURLResponse *r, NSError *e){
    if(e||!d) return;
    NSDictionary *j = [NSJSONSerialization JSONObjectWithData:d options:0 error:nil];
    if(![j isKindOfClass:NSDictionary.class]) return;
    NSString *disp = DMStr(j[@"display_name"]), *nm = DMStr(j[@"name"]);
    if(disp.length){
      dispatch_async(dispatch_get_main_queue(), ^{
        if(!self.hasDroppedPinSheet) return;
        self.droppedTitle = nm.length ? nm : ([disp componentsSeparatedByString:@","].firstObject ?: @"Dropped Pin");
        self.droppedSub = disp;
        [self render:self.model ?: @{}];
      });
    }
  }] resume];
}
- (void)clearRoute:(id)x{
  [self hapticTap];
  self.dirPanel.hidden = YES;
  [self.map setRouteCoordinates:@[]];
}
- (void)routeModeChanged:(UISegmentedControl*)seg{
  NSArray *modes = @[@"driving",@"foot",@"bike"];
  NSString *m = modes[MAX(0, MIN(2, seg.selectedSegmentIndex))];
  [self openDirectionsTo:self.routeDestCoord name:self.routeDestName mode:m];
}
- (void)openDirectionsTo:(CLLocationCoordinate2D)dest name:(NSString*)name mode:(NSString*)mode{
  self.routeDestCoord = dest;
  self.routeDestName = name.length ? name : [NSString stringWithFormat:@"%.4f, %.4f", dest.latitude, dest.longitude];
  self.routeMode = mode.length ? mode : @"driving";
  CLLocation *ul = self.location.location;
  CLLocationCoordinate2D orig = (ul && ul.horizontalAccuracy > 0) ? ul.coordinate : self.map.centerCoordinate;
  self.dirPanel.hidden = NO;
  [self.view bringSubviewToFront:self.dirPanel];
  for(UIView *v in self.dirStack.arrangedSubviews){[self.dirStack removeArrangedSubview:v];[v removeFromSuperview];}
  [self.dirStack addArrangedSubview:[self label:[NSString stringWithFormat:@"Routing to %@…", self.routeDestName] size:15 weight:UIFontWeightSemibold]];
  NSString *urlStr = [NSString stringWithFormat:@"https://router.project-osrm.org/route/v1/%@/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true", self.routeMode, orig.longitude, orig.latitude, dest.longitude, dest.latitude];
  [[NSURLSession.sharedSession dataTaskWithURL:[NSURL URLWithString:urlStr] completionHandler:^(NSData *d, NSURLResponse *r, NSError *e){
    NSDictionary *j = (!e && d) ? [NSJSONSerialization JSONObjectWithData:d options:0 error:nil] : nil;
    NSArray *routes = [j isKindOfClass:NSDictionary.class] ? j[@"routes"] : nil;
    NSDictionary *rt = [routes isKindOfClass:NSArray.class] ? routes.firstObject : nil;
    dispatch_async(dispatch_get_main_queue(), ^{
      for(UIView *v in self.dirStack.arrangedSubviews){[self.dirStack removeArrangedSubview:v];[v removeFromSuperview];}
      UIStackView *hdr = [UIStackView new]; hdr.axis = UILayoutConstraintAxisHorizontal; hdr.alignment = UIStackViewAlignmentCenter; hdr.spacing = 8;
      if(!rt){
        [hdr addArrangedSubview:[self label:@"No route found" size:15 weight:UIFontWeightBold]];
        [hdr addArrangedSubview:[self button:@"Close" action:@selector(clearRoute:)]];
        [self.dirStack addArrangedSubview:hdr];
        return;
      }
      double dist = [rt[@"distance"] doubleValue], dur = [rt[@"duration"] doubleValue];
      NSInteger mins = MAX(1, (NSInteger)llround(dur / 60.0));
      NSString *durStr = mins >= 60 ? [NSString stringWithFormat:@"%ld hr %ld min", (long)(mins/60), (long)(mins%60)] : [NSString stringWithFormat:@"%ld min", (long)mins];
      [hdr addArrangedSubview:[self label:[NSString stringWithFormat:@"%@ · %@", durStr, [self formatDistanceMeters:dist]] size:17 weight:UIFontWeightBold]];
      UIButton *cb = [self button:@"Close" action:@selector(clearRoute:)];
      cb.contentEdgeInsets = UIEdgeInsetsMake(5,10,5,10); cb.titleLabel.font = [UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
      [hdr addArrangedSubview:cb];
      [self.dirStack addArrangedSubview:hdr];
      UISegmentedControl *seg = [[UISegmentedControl alloc] initWithItems:@[@"Drive",@"Walk",@"Bike"]];
      seg.selectedSegmentIndex = [self.routeMode isEqual:@"foot"] ? 1 : ([self.routeMode isEqual:@"bike"] ? 2 : 0);
      [seg addTarget:self action:@selector(routeModeChanged:) forControlEvents:UIControlEventValueChanged];
      [self.dirStack addArrangedSubview:seg];
      NSArray *coords = rt[@"geometry"][@"coordinates"];
      NSMutableArray<NSValue*> *pts = [NSMutableArray arrayWithCapacity:coords.count];
      for(NSArray *pair in coords){
        if([pair isKindOfClass:NSArray.class] && pair.count >= 2){
          [pts addObject:[NSValue valueWithCGPoint:CGPointMake([pair[1] doubleValue], [pair[0] doubleValue])]];
        }
      }
      [self.map setRouteCoordinates:pts];
      NSArray *legs = rt[@"legs"];
      NSArray *steps = ([legs isKindOfClass:NSArray.class] && legs.count) ? legs.firstObject[@"steps"] : @[];
      NSInteger shown = 0;
      for(NSDictionary *st in steps){
        if(shown++ >= 8) break;
        NSDictionary *mv = [st[@"maneuver"] isKindOfClass:NSDictionary.class] ? st[@"maneuver"] : @{};
        NSString *txt = [NSString stringWithFormat:@"%@ %@ %@ (%@)", DMStr(mv[@"type"]), DMStr(mv[@"modifier"]), DMStr(st[@"name"]), [self formatDistanceMeters:[st[@"distance"] doubleValue]]];
        UILabel *sl = [self label:[txt stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceCharacterSet] size:13 weight:UIFontWeightRegular];
        sl.textColor = UIColor.secondaryLabelColor;
        [self.dirStack addArrangedSubview:sl];
      }
    });
  }] resume];
}
- (void)runSearchQuery:(NSString*)q{DMEvent(@"search",@{@"value":q?:@""});[self queryGlobal:q?:@""];}
- (void)searchBar:(UISearchBar*)s textDidChange:(NSString*)q{
  [NSObject cancelPreviousPerformRequestsWithTarget:self];
  [self performSelector:@selector(runSearchQuery:) withObject:(q?:@"") afterDelay:0.15];
}
- (void)searchBarSearchButtonClicked:(UISearchBar*)s{
  [s resignFirstResponder];
  [NSObject cancelPreviousPerformRequestsWithTarget:self];
  NSString *q = [s.text ?: @"" stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
  DMEvent(@"search-submit",@{@"value":q});
  if(!q.length) return;
  CLLocationCoordinate2D c = self.map.centerCoordinate;
  double span = fmax(0.05, 90.0 / pow(2.0, MAX(1, self.map.zoomLevel - 1)));
  NSString *vb = [NSString stringWithFormat:@"%.4f,%.4f,%.4f,%.4f", fmax(-180.0, c.longitude-span), fmin(85.0, c.latitude+span), fmin(180.0, c.longitude+span), fmax(-85.0, c.latitude-span)];
  NSURLComponents *pc = [NSURLComponents componentsWithString:@"https://nominatim.openstreetmap.org/search"];
  pc.queryItems = @[
    [NSURLQueryItem queryItemWithName:@"format" value:@"json"],
    [NSURLQueryItem queryItemWithName:@"limit" value:@"3"],
    [NSURLQueryItem queryItemWithName:@"bounded" value:@"1"],
    [NSURLQueryItem queryItemWithName:@"viewbox" value:vb],
    [NSURLQueryItem queryItemWithName:@"q" value:q]
  ];
  NSMutableURLRequest *req = [NSMutableURLRequest requestWithURL:pc.URL];
  [req setValue:@"DatomMaps/1.0 (iOS)" forHTTPHeaderField:@"User-Agent"];
  [[NSURLSession.sharedSession dataTaskWithRequest:req completionHandler:^(NSData *d, NSURLResponse *r, NSError *e){
    if(e||!d) return;
    NSArray *rows = [NSJSONSerialization JSONObjectWithData:d options:0 error:nil];
    if(![rows isKindOfClass:NSArray.class] || !rows.count) return;
    NSDictionary *best = rows.firstObject;
    CLLocationCoordinate2D target = CLLocationCoordinate2DMake([best[@"lat"] doubleValue], [best[@"lon"] doubleValue]);
    dispatch_async(dispatch_get_main_queue(), ^{
      self.resultsScroll.hidden = YES;
      [self.map flyToCoordinate:target zoom:16];
      self.droppedCoord = target;
      self.droppedTitle = [DMStr(best[@"display_name"]) componentsSeparatedByString:@","].firstObject ?: q;
      self.droppedSub = DMStr(best[@"display_name"]);
      self.hasDroppedPinSheet = YES;
      [self.map setDroppedPin:target visible:YES];
      [self render:self.model ?: @{}];
    });
  }] resume];
}
- (void)recentSearch:(UIButton*)b{NSString *q=b.accessibilityIdentifier?:@"";[self.search becomeFirstResponder];self.search.text=q;DMEvent(@"search-submit",@{@"value":q});}
- (void)clearRecents:(id)b{DMEvent(@"clear-recents",@{});}
- (void)contactPlace:(UIButton*)b{DMEvent(@"open-contact",@{@"id":self.selectedID?:@"",@"value":[(b.currentTitle?:@"") containsString:@"Website"]?@"website":@"phone"});}
- (void)pickSearchResult:(UIButton*)b{
  [self.search resignFirstResponder];
  self.resultsScroll.hidden=YES;
  NSString *pid = b.accessibilityIdentifier ?: @"";
  if(b.accessibilityValue.length){
    NSArray *c = [b.accessibilityValue componentsSeparatedByString:@","];
    if(c.count==2){
      self.map.zoomLevel = 16;
      [self.map recenterOn:CLLocationCoordinate2DMake([c[0] doubleValue],[c[1] doubleValue])];
    }
  }
  DMEvent(@"select-place",@{@"id":pid});
}
- (void)category:(UIButton*)b{DMEvent(@"category",@{@"value":b.accessibilityIdentifier?:@""});}
- (void)topAction:(UIButton*)b{if([b.accessibilityIdentifier isEqual:@"open-now"])DMEvent(@"open-now",@{});else DMEvent(@"map-layer",@{@"value":b.accessibilityValue?:@"standard"});}
- (void)tab:(UIButton*)b{self.localSettingsOpen=NO;DMEvent(@"tab",@{@"value":@[@"explore",@"you",@"contribute"][b.tag]});}
- (void)profile:(id)x{
  [self hapticTap];
  [self openAccountModal:x];
}
- (UIButton*)menuRowButton:(NSString*)title icon:(NSString*)sym action:(SEL)sel{
  UIButton *b = [UIButton buttonWithType:UIButtonTypeSystem];
  [b setTitle:title forState:UIControlStateNormal];
  [b setImage:[UIImage systemImageNamed:sym] forState:UIControlStateNormal];
  [b setTitleColor:UIColor.labelColor forState:UIControlStateNormal];
  b.tintColor = UIColor.secondaryLabelColor;
  b.titleLabel.font = [UIFont systemFontOfSize:15 weight:UIFontWeightMedium];
  b.contentHorizontalAlignment = UIControlContentHorizontalAlignmentLeft;
  b.contentEdgeInsets = UIEdgeInsetsMake(12, 12, 12, 12);
  b.imageEdgeInsets = UIEdgeInsetsMake(0, 0, 0, 12);
  b.titleEdgeInsets = UIEdgeInsetsMake(0, 10, 0, 0);
  b.backgroundColor = UIColor.secondarySystemBackgroundColor;
  b.layer.cornerRadius = 12;
  if(sel) [b addTarget:self action:sel forControlEvents:UIControlEventTouchUpInside];
  return b;
}
- (void)rebuildAccountModal{
  if(!self.accountModalStack) return;
  for(UIView *v in self.accountModalStack.arrangedSubviews){[self.accountModalStack removeArrangedSubview:v];[v removeFromSuperview];}
  NSDictionary *m = self.model ?: @{};
  NSDictionary *ys = [m[@"you_sheet"] isKindOfClass:NSDictionary.class] ? m[@"you_sheet"] : @{};
  NSDictionary *w = [ys[@"wallet"] isKindOfClass:NSDictionary.class] ? ys[@"wallet"] : @{};
  NSDictionary *prof = [w[@"profile"] isKindOfClass:NSDictionary.class] ? w[@"profile"] : @{};
  NSDictionary *bals = [w[@"balances"] isKindOfClass:NSDictionary.class] ? w[@"balances"] : @{};
  NSString *addr = DMStr(w[@"address"]), *pname = DMStr(prof[@"name"]);
  BOOL connected = [DMStr(w[@"mode"]) isEqual:@"connected"] && addr.length > 0;
  NSString *atlsStr = [bals[@"atls"] respondsToSelector:@selector(longLongValue)] ? [NSString stringWithFormat:@"%lld ATLS", [bals[@"atls"] longLongValue]] : @"— ATLS";
  NSString *algoStr = [bals[@"algo"] respondsToSelector:@selector(doubleValue)] ? [NSString stringWithFormat:@"%.4f ALGO", [bals[@"algo"] doubleValue]] : @"— ALGO";

  UIStackView *cStack = nil; UIView *cCard = [self cardViewWithStack:&cStack];
  UIStackView *hero = [UIStackView new]; hero.axis = UILayoutConstraintAxisHorizontal; hero.alignment = UIStackViewAlignmentCenter; hero.spacing = 14;
  [hero addArrangedSubview:[self avatarViewWithProfile:prof connected:connected size:62]];
  UIStackView *meta = [UIStackView new]; meta.axis = UILayoutConstraintAxisVertical; meta.spacing = 3;
  [meta addArrangedSubview:[self label:(pname.length ? pname : @"Datom Explorer") size:18 weight:UIFontWeightBold]];
  UILabel *sub = [self label:(connected ? [NSString stringWithFormat:@"%@...%@", [addr substringToIndex:6], [addr substringFromIndex:addr.length-6]] : @"Guest account") size:13 weight:UIFontWeightRegular];
  sub.textColor = UIColor.secondaryLabelColor;
  [meta addArrangedSubview:sub];
  UILabel *bal = [self label:[NSString stringWithFormat:@"%@ · %@", atlsStr, algoStr] size:13 weight:UIFontWeightSemibold];
  bal.textColor = UIColor.systemBlueColor;
  [meta addArrangedSubview:bal];
  [hero addArrangedSubview:meta];
  [cStack addArrangedSubview:hero];
  UIStackView *wRow = [UIStackView new]; wRow.distribution = UIStackViewDistributionFillEqually; wRow.spacing = 8;
  if(connected){
    [wRow addArrangedSubview:[self primaryButton:@"Refresh ATLS" action:@selector(refreshATLSBalance:) color:UIColor.systemBlueColor]];
    UIButton *so = [self button:@"Sign out" action:@selector(walletDisconnect:)];
    [so setTitleColor:UIColor.systemRedColor forState:UIControlStateNormal];
    [wRow addArrangedSubview:so];
  } else {
    UIButton *pera = [self button:@"Connect Pera" action:@selector(walletConnectPera:)];
    pera.backgroundColor = UIColor.systemYellowColor;
    [wRow addArrangedSubview:pera];
    [wRow addArrangedSubview:[self button:@"Enter Address" action:@selector(walletEnterAddress:)]];
  }
  [cStack addArrangedSubview:wRow];
  [self.accountModalStack addArrangedSubview:cCard];

  [self.accountModalStack addArrangedSubview:[self menuRowButton:@"Change Profile Picture" icon:@"camera" action:@selector(pickProfilePhoto:)]];
  [self.accountModalStack addArrangedSubview:[self menuRowButton:@"Your Profile & Saved Places" icon:@"person.circle" action:@selector(accountOpenYou:)]];
  [self.accountModalStack addArrangedSubview:[self menuRowButton:@"Edit Display Name" icon:@"pencil" action:@selector(walletEditName:)]];
  [self.accountModalStack addArrangedSubview:[self menuRowButton:@"Your Data in datom.maps (d5)" icon:@"square.and.arrow.up" action:@selector(exportUserDatoms:)]];
  [self.accountModalStack addArrangedSubview:[self menuRowButton:@"Copy ATLS Treasury (57NTVF...3734)" icon:@"wallet.pass" action:@selector(copyTreasuryAddress:)]];
  [self.accountModalStack addArrangedSubview:[self menuRowButton:@"Settings" icon:@"gearshape" action:@selector(accountOpenSettings:)]];
}
- (void)copyTreasuryAddress:(id)x{
  UIPasteboard.generalPasteboard.string = @"57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734";
  [self showToast:@"ATLS Treasury address copied"];
}
- (void)accountOpenYou:(id)x{
  [self dismissViewControllerAnimated:YES completion:^{ DMEvent(@"tab",@{@"value":@"you"}); }];
}
- (void)accountOpenSettings:(id)x{
  [self dismissViewControllerAnimated:YES completion:^{ [self openSettings:nil]; }];
}
- (void)openAccountModal:(id)x{
  UIViewController *vc = [UIViewController new];
  vc.view.backgroundColor = UIColor.systemBackgroundColor;
  self.accountModalVC = vc;
  UILabel *brand = [self label:@"datom.maps" size:20 weight:UIFontWeightBold]; brand.translatesAutoresizingMaskIntoConstraints = NO;
  UIButton *done = [self button:@"Done" action:@selector(dismissSettingsModal:)]; done.translatesAutoresizingMaskIntoConstraints = NO;
  UIScrollView *sc = [UIScrollView new]; sc.translatesAutoresizingMaskIntoConstraints = NO;
  UIStackView *st = [UIStackView new]; st.axis = UILayoutConstraintAxisVertical; st.spacing = 10;
  st.layoutMargins = UIEdgeInsetsMake(8,16,28,16); st.layoutMarginsRelativeArrangement = YES; st.translatesAutoresizingMaskIntoConstraints = NO;
  self.accountModalStack = st;
  [vc.view addSubview:brand]; [vc.view addSubview:done]; [vc.view addSubview:sc]; [sc addSubview:st];
  UILayoutGuide *g = vc.view.safeAreaLayoutGuide;
  [NSLayoutConstraint activateConstraints:@[
    [brand.topAnchor constraintEqualToAnchor:g.topAnchor constant:16],[brand.centerXAnchor constraintEqualToAnchor:g.centerXAnchor],
    [done.centerYAnchor constraintEqualToAnchor:brand.centerYAnchor],[done.trailingAnchor constraintEqualToAnchor:g.trailingAnchor constant:-16],
    [sc.topAnchor constraintEqualToAnchor:brand.bottomAnchor constant:12],[sc.leadingAnchor constraintEqualToAnchor:g.leadingAnchor],[sc.trailingAnchor constraintEqualToAnchor:g.trailingAnchor],[sc.bottomAnchor constraintEqualToAnchor:vc.view.bottomAnchor],
    [st.topAnchor constraintEqualToAnchor:sc.contentLayoutGuide.topAnchor],[st.bottomAnchor constraintEqualToAnchor:sc.contentLayoutGuide.bottomAnchor],
    [st.leadingAnchor constraintEqualToAnchor:sc.contentLayoutGuide.leadingAnchor],[st.trailingAnchor constraintEqualToAnchor:sc.contentLayoutGuide.trailingAnchor],
    [st.widthAnchor constraintEqualToAnchor:sc.frameLayoutGuide.widthAnchor]
  ]];
  [self rebuildAccountModal];
  [self presentViewController:vc animated:YES completion:nil];
}
- (UIView*)settingSwitchRow:(NSString*)title subtitle:(NSString*)sub isOn:(BOOL)on tag:(NSInteger)tag{
  UIStackView *row = [UIStackView new];
  row.axis = UILayoutConstraintAxisHorizontal;
  row.alignment = UIStackViewAlignmentCenter;
  row.spacing = 12;
  UIStackView *txt = [UIStackView new];
  txt.axis = UILayoutConstraintAxisVertical;
  txt.spacing = 2;
  [txt addArrangedSubview:[self label:title size:15 weight:UIFontWeightSemibold]];
  if(sub.length){
    UILabel *sl = [self label:sub size:12 weight:UIFontWeightRegular];
    sl.textColor = UIColor.secondaryLabelColor;
    [txt addArrangedSubview:sl];
  }
  UISwitch *sw = [UISwitch new];
  sw.on = on;
  sw.tag = tag;
  [sw addTarget:self action:@selector(settingsSwitchChanged:) forControlEvents:UIControlEventValueChanged];
  [row addArrangedSubview:txt];
  [row addArrangedSubview:sw];
  return row;
}
- (void)populateSettingsStack:(UIStackView*)target isModal:(BOOL)isModal{
  for(UIView *v in target.arrangedSubviews){[target removeArrangedSubview:v];[v removeFromSuperview];}
  NSDictionary *m = self.model ?: @{};
  NSDictionary *ys = [m[@"you_sheet"] isKindOfClass:NSDictionary.class] ? m[@"you_sheet"] : @{};
  NSDictionary *w = [ys[@"wallet"] isKindOfClass:NSDictionary.class] ? ys[@"wallet"] : @{};
  NSDictionary *prof = [w[@"profile"] isKindOfClass:NSDictionary.class] ? w[@"profile"] : @{};
  NSDictionary *st = [m[@"settings"] isKindOfClass:NSDictionary.class] ? m[@"settings"] : @{};
  NSDictionary *top = [m[@"top_bar"] isKindOfClass:NSDictionary.class] ? m[@"top_bar"] : @{};
  NSString *mode = DMStr(w[@"mode"]), *addr = DMStr(w[@"address"]), *pname = DMStr(prof[@"name"]), *av = DMStr(prof[@"avatar"]);
  BOOL connected = [mode isEqual:@"connected"] && addr.length > 0;

  // Profile & Avatar Card
  UIStackView *profStack = nil;
  UIView *profCard = [self cardViewWithStack:&profStack];
  [profStack addArrangedSubview:[self label:@"Profile & Picture" size:17 weight:UIFontWeightBold]];

  UIStackView *hero = [UIStackView new];
  hero.axis = UILayoutConstraintAxisHorizontal;
  hero.alignment = UIStackViewAlignmentCenter;
  hero.spacing = 14;
  [hero addArrangedSubview:[self avatarViewWithProfile:prof connected:connected size:68]];
  UIStackView *meta = [UIStackView new];
  meta.axis = UILayoutConstraintAxisVertical;
  meta.spacing = 4;
  [meta addArrangedSubview:[self label:(pname.length ? pname : @"Datom Explorer") size:18 weight:UIFontWeightBold]];
  UILabel *badge = [self pillLabel:(connected ? [NSString stringWithFormat:@"Pera · %@...%@", [addr substringToIndex:6], [addr substringFromIndex:addr.length-4]] : @"Guest Mode")
                                bg:(connected ? [UIColor.systemGreenColor colorWithAlphaComponent:0.18] : [UIColor.systemBlueColor colorWithAlphaComponent:0.14])
                                fg:(connected ? UIColor.systemGreenColor : UIColor.systemBlueColor)];
  UIStackView *badgeWrap = [[UIStackView alloc] initWithArrangedSubviews:@[badge, [UIView new]]];
  badgeWrap.axis = UILayoutConstraintAxisHorizontal;
  [meta addArrangedSubview:badgeWrap];
  [hero addArrangedSubview:meta];
  [profStack addArrangedSubview:hero];

  UIStackView *photoBtns = [UIStackView new];
  photoBtns.distribution = UIStackViewDistributionFillEqually;
  photoBtns.spacing = 8;
  [photoBtns addArrangedSubview:[self primaryButton:@"Choose Photo" action:@selector(pickProfilePhoto:) color:UIColor.systemBlueColor]];
  [photoBtns addArrangedSubview:[self button:@"Edit Name" action:@selector(walletEditName:)]];
  [profStack addArrangedSubview:photoBtns];
  if(av.length){
    UIButton *rm = [self button:@"Remove Profile Picture" action:@selector(removeProfilePhoto:)];
    [rm setTitleColor:UIColor.systemRedColor forState:UIControlStateNormal];
    [profStack addArrangedSubview:rm];
  }

  UILabel *presetHdr = [self label:@"Quick Avatar Badges" size:13 weight:UIFontWeightSemibold];
  presetHdr.textColor = UIColor.secondaryLabelColor;
  [profStack addArrangedSubview:presetHdr];
  UIStackView *presetRow = [UIStackView new];
  presetRow.distribution = UIStackViewDistributionEqualSpacing;
  presetRow.alignment = UIStackViewAlignmentCenter;
  NSArray *presetKeys = @[@"compass",@"globe",@"mountain",@"bolt",@"leaf",@"wallet"];
  for(NSString *pk in presetKeys){
    UIButton *pb = [UIButton buttonWithType:UIButtonTypeSystem];
    pb.translatesAutoresizingMaskIntoConstraints = NO;
    [pb.widthAnchor constraintEqualToConstant:42].active = YES;
    [pb.heightAnchor constraintEqualToConstant:42].active = YES;
    pb.layer.cornerRadius = 21;
    pb.backgroundColor = [DMRoot presetColor:pk];
    pb.tintColor = UIColor.whiteColor;
    [pb setImage:[UIImage systemImageNamed:[DMRoot avatarPresets][pk]] forState:UIControlStateNormal];
    if([av isEqual:[NSString stringWithFormat:@"preset:%@", pk]]){
      pb.layer.borderWidth = 3;
      pb.layer.borderColor = UIColor.labelColor.CGColor;
    }
    pb.accessibilityIdentifier = pk;
    [pb addTarget:self action:@selector(pickPresetAvatar:) forControlEvents:UIControlEventTouchUpInside];
    [presetRow addArrangedSubview:pb];
  }
  [profStack addArrangedSubview:presetRow];
  [target addArrangedSubview:profCard];

  // Preferences Card
  UIStackView *prefStack = nil;
  UIView *prefCard = [self cardViewWithStack:&prefStack];
  [prefStack addArrangedSubview:[self label:@"Map & App Preferences" size:17 weight:UIFontWeightBold]];

  UILabel *unitLbl = [self label:@"Distance Units" size:13 weight:UIFontWeightSemibold];
  unitLbl.textColor = UIColor.secondaryLabelColor;
  [prefStack addArrangedSubview:unitLbl];
  UISegmentedControl *unitSeg = [[UISegmentedControl alloc] initWithItems:@[@"Miles (mi)", @"Kilometers (km)"]];
  unitSeg.selectedSegmentIndex = [DMStr(st[@"distance_unit"]) isEqual:@"km"] ? 1 : 0;
  [unitSeg addTarget:self action:@selector(settingsUnitChanged:) forControlEvents:UIControlEventValueChanged];
  [prefStack addArrangedSubview:unitSeg];

  UILabel *layerLbl = [self label:@"Map Style" size:13 weight:UIFontWeightSemibold];
  layerLbl.textColor = UIColor.secondaryLabelColor;
  [prefStack addArrangedSubview:layerLbl];
  UISegmentedControl *layerSeg = [[UISegmentedControl alloc] initWithItems:@[@"Standard", @"Humanitarian", @"Cycle"]];
  NSString *curLayer = DMStr(top[@"map_layer"]);
  layerSeg.selectedSegmentIndex = [curLayer isEqual:@"humanitarian"] ? 1 : ([curLayer isEqual:@"cycle"] ? 2 : 0);
  [layerSeg addTarget:self action:@selector(settingsLayerChanged:) forControlEvents:UIControlEventValueChanged];
  [prefStack addArrangedSubview:layerSeg];

  [prefStack addArrangedSubview:[self settingSwitchRow:@"Auto-Center on GPS" subtitle:@"Follow your location when tapping My Location" isOn:(st[@"auto_center"] ? [st[@"auto_center"] boolValue] : YES) tag:1]];
  [prefStack addArrangedSubview:[self settingSwitchRow:@"Haptic Feedback" subtitle:@"Subtle tactile feedback on actions" isOn:(st[@"haptics"] ? [st[@"haptics"] boolValue] : YES) tag:2]];
  [prefStack addArrangedSubview:[self settingSwitchRow:@"Show ATLS Balance" subtitle:@"Display ASA 3804567837 in profile" isOn:(st[@"show_atls_badge"] ? [st[@"show_atls_badge"] boolValue] : YES) tag:3]];
  [target addArrangedSubview:prefCard];

  // Wallet & ATLS Card
  NSDictionary *bals = [w[@"balances"] isKindOfClass:NSDictionary.class] ? w[@"balances"] : @{};
  NSString *atlsStr = [bals[@"atls"] respondsToSelector:@selector(longLongValue)] ? [NSString stringWithFormat:@"%lld ATLS", [bals[@"atls"] longLongValue]] : @"— ATLS";
  NSString *algoStr = [bals[@"algo"] respondsToSelector:@selector(doubleValue)] ? [NSString stringWithFormat:@"%.4f ALGO", [bals[@"algo"] doubleValue]] : @"— ALGO";
  UIStackView *walStack = nil;
  UIView *walCard = [self cardViewWithStack:&walStack];
  [walStack addArrangedSubview:[self label:@"ATLS & Algorand Wallet" size:17 weight:UIFontWeightBold]];
  [walStack addArrangedSubview:[self label:[NSString stringWithFormat:@"ASA 3804567837 · %@ · %@", atlsStr, algoStr] size:14 weight:UIFontWeightMedium]];
  if(connected){
    UIStackView *wbtns = [UIStackView new]; wbtns.distribution = UIStackViewDistributionFillEqually; wbtns.spacing = 8;
    [wbtns addArrangedSubview:[self primaryButton:@"Refresh ATLS" action:@selector(refreshATLSBalance:) color:UIColor.systemBlueColor]];
    UIButton *disc = [self button:@"Disconnect" action:@selector(walletDisconnect:)];
    [disc setTitleColor:UIColor.systemRedColor forState:UIControlStateNormal];
    [wbtns addArrangedSubview:disc];
    [walStack addArrangedSubview:wbtns];
  } else {
    UIButton *pera = [self button:@"Connect Pera Algo Wallet" action:@selector(walletConnectPera:)];
    pera.backgroundColor = UIColor.systemYellowColor;
    [walStack addArrangedSubview:pera];
  }
  [target addArrangedSubview:walCard];

  // Diagnostics Card
  UIStackView *diagStack = nil;
  UIView *diagCard = [self cardViewWithStack:&diagStack];
  [diagStack addArrangedSubview:[self label:@"Diagnostics & Logs" size:17 weight:UIFontWeightBold]];
  [diagStack addArrangedSubview:[self primaryButton:@"Copy Debug Logs" action:@selector(copyDebugLogs:) color:UIColor.systemBlueColor]];
  self.logCopyStatus = [self label:@"" size:13 weight:UIFontWeightMedium];
  self.logCopyStatus.textColor = UIColor.systemGreenColor;
  [diagStack addArrangedSubview:self.logCopyStatus];
  UITextView *tv = [UITextView new];
  tv.editable = NO;
  tv.font = [UIFont monospacedSystemFontOfSize:11 weight:UIFontWeightRegular];
  tv.backgroundColor = UIColor.systemBackgroundColor;
  tv.layer.cornerRadius = 10;
  tv.text = DMGetDebugLogs();
  tv.translatesAutoresizingMaskIntoConstraints = NO;
  [tv.heightAnchor constraintEqualToConstant:(isModal ? 180 : 140)].active = YES;
  [diagStack addArrangedSubview:tv];
  [target addArrangedSubview:diagCard];

  if(!isModal) [target addArrangedSubview:[self button:@"Close" action:@selector(closeSheet:)]];
}
- (void)rebuildSettingsModal{
  if(self.settingsModalStack) [self populateSettingsStack:self.settingsModalStack isModal:YES];
}
- (void)openSettings:(id)x{
  [self hapticTap];
  DMLog(@"openSettings tapped");
  UIViewController *vc = [UIViewController new];
  vc.view.backgroundColor = UIColor.systemBackgroundColor;
  self.settingsModalVC = vc;

  UILabel *title = [self label:@"Settings" size:26 weight:UIFontWeightBold];
  title.translatesAutoresizingMaskIntoConstraints = NO;
  UIButton *doneBtn = [self button:@"Done" action:@selector(dismissSettingsModal:)];
  doneBtn.translatesAutoresizingMaskIntoConstraints = NO;
  UIScrollView *sc = [UIScrollView new];
  sc.translatesAutoresizingMaskIntoConstraints = NO;
  UIStackView *st = [UIStackView new];
  st.axis = UILayoutConstraintAxisVertical;
  st.spacing = 14;
  st.layoutMargins = UIEdgeInsetsMake(8,16,28,16);
  st.layoutMarginsRelativeArrangement = YES;
  st.translatesAutoresizingMaskIntoConstraints = NO;
  self.settingsModalStack = st;

  [vc.view addSubview:title];
  [vc.view addSubview:doneBtn];
  [vc.view addSubview:sc];
  [sc addSubview:st];
  UILayoutGuide *g = vc.view.safeAreaLayoutGuide;
  [NSLayoutConstraint activateConstraints:@[
    [title.topAnchor constraintEqualToAnchor:g.topAnchor constant:16],
    [title.leadingAnchor constraintEqualToAnchor:g.leadingAnchor constant:16],
    [doneBtn.centerYAnchor constraintEqualToAnchor:title.centerYAnchor],
    [doneBtn.trailingAnchor constraintEqualToAnchor:g.trailingAnchor constant:-16],
    [sc.topAnchor constraintEqualToAnchor:title.bottomAnchor constant:10],
    [sc.leadingAnchor constraintEqualToAnchor:g.leadingAnchor],
    [sc.trailingAnchor constraintEqualToAnchor:g.trailingAnchor],
    [sc.bottomAnchor constraintEqualToAnchor:vc.view.bottomAnchor],
    [st.topAnchor constraintEqualToAnchor:sc.contentLayoutGuide.topAnchor],
    [st.bottomAnchor constraintEqualToAnchor:sc.contentLayoutGuide.bottomAnchor],
    [st.leadingAnchor constraintEqualToAnchor:sc.contentLayoutGuide.leadingAnchor],
    [st.trailingAnchor constraintEqualToAnchor:sc.contentLayoutGuide.trailingAnchor],
    [st.widthAnchor constraintEqualToAnchor:sc.frameLayoutGuide.widthAnchor]
  ]];
  [self populateSettingsStack:st isModal:YES];
  [self presentViewController:vc animated:YES completion:nil];
}
- (void)dismissSettingsModal:(id)x{
  [self hapticTap];
  [self dismissViewControllerAnimated:YES completion:nil];
}
- (void)pickProfilePhoto:(id)x{
  [self hapticTap];
  self.pickingProfilePhoto = YES;
  PHPickerConfiguration *c = [PHPickerConfiguration new];
  c.filter = PHPickerFilter.imagesFilter;
  c.selectionLimit = 1;
  PHPickerViewController *p = [[PHPickerViewController alloc] initWithConfiguration:c];
  p.delegate = self;
  UIViewController *host = self.presentedViewController ?: self;
  [host presentViewController:p animated:YES completion:nil];
}
- (void)removeProfilePhoto:(id)x{
  [self hapticTap];
  DMEvent(@"profile-avatar", @{@"avatar": @""});
}
- (void)pickPresetAvatar:(UIButton*)b{
  [self hapticTap];
  NSString *key = b.accessibilityIdentifier ?: @"compass";
  DMEvent(@"profile-avatar", @{@"avatar": [NSString stringWithFormat:@"preset:%@", key]});
}
- (void)settingsUnitChanged:(UISegmentedControl*)seg{
  [self hapticTap];
  DMEvent(@"settings-update", @{@"distance_unit": (seg.selectedSegmentIndex == 1 ? @"km" : @"mi")});
}
- (void)settingsLayerChanged:(UISegmentedControl*)seg{
  [self hapticTap];
  NSArray *layers = @[@"standard", @"humanitarian", @"cycle"];
  NSInteger idx = MAX(0, MIN(2, seg.selectedSegmentIndex));
  DMEvent(@"map-layer", @{@"value": layers[idx]});
}
- (void)settingsSwitchChanged:(UISwitch*)sw{
  [self hapticTap];
  NSString *key = sw.tag == 1 ? @"auto_center" : (sw.tag == 2 ? @"haptics" : @"show_atls_badge");
  DMEvent(@"settings-update", @{key: @(sw.isOn)});
}
- (void)copyDebugLogs:(id)x{
  NSString *logs = DMGetDebugLogs();
  UIPasteboard.generalPasteboard.string = logs;
  DMLog(@"copied %lu chars of debug logs to clipboard", (unsigned long)logs.length);
  if(self.logCopyStatus) self.logCopyStatus.text = [NSString stringWithFormat:@"Copied %lu chars to clipboard.", (unsigned long)logs.length];
}
- (void)zoomIn:(id)x{[self hapticTap];[self.map zoomBy:1];}
- (void)zoomOut:(id)x{[self hapticTap];[self.map zoomBy:-1];}
- (void)triggerLocationRequest{
  [self ensureLocationManager];
  CLAuthorizationStatus st = self.location.authorizationStatus;
  DMLog(@"triggerLocationRequest auth=%d", (int)st);
  if(st == kCLAuthorizationStatusNotDetermined){
    [self showToast:@"Requesting location permission…"];
    [self.location requestWhenInUseAuthorization];
    [self.location startUpdatingLocation];
  } else if(st == kCLAuthorizationStatusAuthorizedWhenInUse || st == kCLAuthorizationStatusAuthorizedAlways){
    self.lastLocationApplyTime = 0;
    CLLocation *cached = self.location.location;
    if(cached && cached.horizontalAccuracy > 0 && fabs(cached.timestamp.timeIntervalSinceNow) < 120.0){
      [self.map setUserLocation:cached.coordinate accuracy:cached.horizontalAccuracy];
      [self.map flyToCoordinate:cached.coordinate zoom:17];
      [self showToast:[NSString stringWithFormat:@"Located (±%.0f m)", MAX(1.0, cached.horizontalAccuracy)]];
      [self syncCameraNow];
    } else {
      [self showToast:@"Locating…"];
    }
    [self.location startUpdatingLocation];
    [self.location requestLocation];
  } else {
    [self showToast:@"Location permission denied — open Settings"];
    UIAlertController *a=[UIAlertController alertControllerWithTitle:@"Location Permission Needed" message:@"Enable Location Access in Settings so Datom Maps can zoom to your exact area." preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"Open Settings" style:UIAlertActionStyleDefault handler:^(UIAlertAction *act){
      [UIApplication.sharedApplication openURL:[NSURL URLWithString:UIApplicationOpenSettingsURLString] options:@{} completionHandler:nil];
    }]];
    [a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
    [(self.presentedViewController ?: self) presentViewController:a animated:YES completion:nil];
  }
}
- (void)recenter:(id)x{
  [self hapticTap];
  [self triggerLocationRequest];
}
- (void)locationManager:(CLLocationManager*)m didUpdateLocations:(NSArray<CLLocation*>*)a{
  if(!a.count)return;
  CLLocation *loc = a.lastObject;
  if(loc.horizontalAccuracy > 0 && loc.horizontalAccuracy <= 65) [m stopUpdatingLocation];
  NSTimeInterval now = [NSDate timeIntervalSinceReferenceDate];
  if(now - self.lastLocationApplyTime < 1.2) return;
  self.lastLocationApplyTime = now;
  DMLog(@"location update %.5f,%.5f acc=%.1fm", loc.coordinate.latitude, loc.coordinate.longitude, loc.horizontalAccuracy);
  [self showToast:[NSString stringWithFormat:@"Located (±%.0f m)", MAX(1.0, loc.horizontalAccuracy)]];
  [self.map setUserLocation:loc.coordinate accuracy:loc.horizontalAccuracy];
  [self.map flyToCoordinate:loc.coordinate zoom:MAX(17, self.map.zoomLevel)];
  [self syncCameraNow];
}
- (void)locationManager:(CLLocationManager*)m didFailWithError:(NSError*)e{
  DMLog(@"location error: %@", e.localizedDescription);
  [self showToast:[NSString stringWithFormat:@"Location error: %@", e.localizedDescription]];
}
- (void)locationManagerDidChangeAuthorization:(CLLocationManager*)m{
  CLAuthorizationStatus st=m.authorizationStatus;
  DMLog(@"locationManagerDidChangeAuthorization auth=%d", (int)st);
  if(st==kCLAuthorizationStatusNotDetermined){
    if(UIApplication.sharedApplication.applicationState == UIApplicationStateActive){
      [m requestWhenInUseAuthorization];
    }
  } else if(st==kCLAuthorizationStatusAuthorizedWhenInUse||st==kCLAuthorizationStatusAuthorizedAlways){
    [m startUpdatingLocation];
    [m requestLocation];
  }
}
- (void)dragSheet:(UIPanGestureRecognizer*)p{if(p.state!=UIGestureRecognizerStateEnded)return;CGFloat dy=[p translationInView:self.view].y;if(dy>100){if(self.expanded)DMEvent(@"detent",@{@"value":@"compact"});else DMEvent(@"dismiss-place",@{});}else if(dy < -35)DMEvent(@"detent",@{@"value":@"expanded"});}
- (void)render:(NSDictionary*)m{
  if(![m isKindOfClass:NSDictionary.class])return;
  self.model=m;
  NSDictionary*top=m[@"top_bar"]?:@{};
  NSString*q=DMStr(top[@"search_query"]);
  if(!self.search.isFirstResponder && ![self.search.text isEqual:q])self.search.text=q;
  for(UIView*v in self.resultsStack.arrangedSubviews){[self.resultsStack removeArrangedSubview:v];[v removeFromSuperview];}
  NSArray*sres=[top[@"search_results"] isKindOfClass:NSArray.class]?top[@"search_results"]:@[];
  NSArray*recents=[top[@"recent_searches"] isKindOfClass:NSArray.class]?top[@"recent_searches"]:@[];
  BOOL showRes = (q.length > 0 || (self.search.isFirstResponder && recents.count)) && ![m[@"place_sheet"][@"visible"] boolValue];
  self.resultsScroll.hidden = !showRes;
  if(showRes){
    if(q.length==0){
      [self.resultsStack addArrangedSubview:[self label:@"Recent searches" size:14 weight:UIFontWeightSemibold]];
      for(NSString *recent in recents){ UIButton *b=[self button:recent action:@selector(recentSearch:)]; b.accessibilityIdentifier=recent; [self.resultsStack addArrangedSubview:b]; }
      [self.resultsStack addArrangedSubview:[self button:@"Clear recent searches" action:@selector(clearRecents:)]];
    } else if(!sres.count){
      [self.resultsStack addArrangedSubview:[self label:@"No matching places found." size:14 weight:UIFontWeightRegular]];
    } else {
      for(NSDictionary*sr in sres){
        NSString *nm = DMStr(sr[@"name"]), *cat = DMStr(sr[@"category"]), *addr = DMStr(sr[@"address"]);
        NSString *title = addr.length ? [NSString stringWithFormat:@"%@ — %@ · %@", nm, cat, addr] : [NSString stringWithFormat:@"%@ — %@", nm, cat];
        UIButton *rb = [self button:title action:@selector(pickSearchResult:)];
        rb.contentHorizontalAlignment = UIControlContentHorizontalAlignmentLeft;
        rb.titleLabel.font = [UIFont systemFontOfSize:14 weight:UIFontWeightMedium];
        rb.titleLabel.lineBreakMode = NSLineBreakByTruncatingTail;
        rb.backgroundColor = UIColor.clearColor;
        rb.accessibilityIdentifier = DMStr(sr[@"id"]);
        rb.accessibilityValue = [NSString stringWithFormat:@"%.7f,%.7f", [sr[@"lat"] doubleValue], [sr[@"lng"] doubleValue]];
        [rb.heightAnchor constraintGreaterThanOrEqualToConstant:40].active = YES;
        [self.resultsStack addArrangedSubview:rb];
      }
    }
  }
  NSArray *catsList = [top[@"categories"] isKindOfClass:NSArray.class] ? top[@"categories"] : @[];
  NSString *catSig = [NSString stringWithFormat:@"%@|%@|%@|%lu", top[@"open_now"], top[@"active_category"], top[@"map_layer"], (unsigned long)catsList.count];
  if(![catSig isEqualToString:self.lastCatSig]){
    self.lastCatSig = catSig;
    for(UIView*v in self.catStack.arrangedSubviews){[self.catStack removeArrangedSubview:v];[v removeFromSuperview];}
    BOOL openOn = [top[@"open_now"] boolValue];
    UIButton *openNow=[self button:(openOn?@"Open now ✓":@"Open now") action:@selector(topAction:)];
    openNow.accessibilityIdentifier=@"open-now";
    openNow.titleLabel.font=[UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
    openNow.contentEdgeInsets=UIEdgeInsetsMake(6,13,6,13);
    openNow.layer.cornerRadius=18;
    openNow.backgroundColor=openOn?UIColor.systemBlueColor:UIColor.systemBackgroundColor;
    [openNow setTitleColor:openOn?UIColor.whiteColor:UIColor.labelColor forState:UIControlStateNormal];
    openNow.layer.shadowOpacity=.12; openNow.layer.shadowRadius=4; openNow.layer.shadowOffset=CGSizeMake(0,1);
    [self.catStack addArrangedSubview:openNow];
    NSString *curLayer = DMStr(top[@"map_layer"]);
    if(!curLayer.length) curLayer = @"standard";
    for(NSString *layer in @[@"standard",@"humanitarian",@"cycle"]){
      BOOL activeLayer = [layer isEqualToString:curLayer];
      UIButton *lb=[self button:layer.capitalizedString action:@selector(topAction:)];
      lb.accessibilityIdentifier=@"map-layer";
      lb.accessibilityValue=layer;
      lb.titleLabel.font=[UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
      lb.contentEdgeInsets=UIEdgeInsetsMake(6,13,6,13);
      lb.layer.cornerRadius=18;
      lb.backgroundColor=activeLayer?UIColor.systemBlueColor:UIColor.systemBackgroundColor;
      [lb setTitleColor:activeLayer?UIColor.whiteColor:UIColor.labelColor forState:UIControlStateNormal];
      lb.layer.shadowOpacity=.12; lb.layer.shadowRadius=4; lb.layer.shadowOffset=CGSizeMake(0,1);
      [self.catStack addArrangedSubview:lb];
    }
    for(NSString*n in catsList){
      BOOL activeCat = [n isEqual:top[@"active_category"]];
      UIButton*b=[self button:n action:@selector(category:)];
      b.accessibilityIdentifier=n;
      b.titleLabel.font=[UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
      b.contentEdgeInsets=UIEdgeInsetsMake(6,13,6,13);
      b.layer.cornerRadius=18;
      b.backgroundColor=activeCat?UIColor.systemBlueColor:UIColor.systemBackgroundColor;
      [b setTitleColor:activeCat?UIColor.whiteColor:UIColor.labelColor forState:UIControlStateNormal];
      b.layer.shadowOpacity=.12; b.layer.shadowRadius=4; b.layer.shadowOffset=CGSizeMake(0,1);
      [self.catStack addArrangedSubview:b];
    }
  }
  NSDictionary*map=m[@"map"]?:@{};
  self.map.mapLayer=DMStr(map[@"layer"]);
  NSArray *newMarkers = [map[@"markers"] isKindOfClass:NSArray.class]?map[@"markers"]:@[];
  if(![self.map.markers isEqualToArray:newMarkers]) self.map.markers=newMarkers;
  NSDictionary*c=map[@"center"];
  if([c isKindOfClass:NSDictionary.class]&&self.map.zoomLevel==13)[self.map recenterOn:CLLocationCoordinate2DMake([c[@"lat"] doubleValue],[c[@"lng"] doubleValue])];
  NSDictionary*bar=m[@"bottom_bar"]?:@{};
  NSArray*buttons=((UIStackView*)self.tabBar.subviews.firstObject).arrangedSubviews;
  NSArray*ids=@[@"explore",@"you",@"contribute"];
  for(UIButton*b in buttons){
    BOOL on=[ids[b.tag] isEqual:bar[@"active_tab"]];
    b.backgroundColor=on?UIColor.systemBlueColor:UIColor.clearColor;
    b.tintColor=on?UIColor.whiteColor:UIColor.secondaryLabelColor;
    [b setTitleColor:on?UIColor.whiteColor:UIColor.labelColor forState:UIControlStateNormal];
  }
  NSDictionary*ps=m[@"place_sheet"]?:@{},*ys=m[@"you_sheet"]?:@{},*ss=m[@"settings_sheet"]?:@{},*cs=m[@"contribute_sheet"]?:@{};
  NSDictionary*wtop=[ys[@"wallet"] isKindOfClass:NSDictionary.class]?ys[@"wallet"]:@{};
  [self updateProfileButtonAppearance:wtop];
  if(self.settingsModalVC && self.settingsModalVC.presentingViewController) [self rebuildSettingsModal];
  if(self.accountModalVC && self.accountModalVC.presentingViewController) [self rebuildAccountModal];
  NSDictionary*p=ps[@"place"];
  BOOL place=[ps[@"visible"] boolValue]&&[p isKindOfClass:NSDictionary.class];
  BOOL you=[ys[@"visible"] boolValue], set=self.localSettingsOpen||[ss[@"visible"] boolValue], con=[cs[@"visible"] boolValue];
  BOOL pinSheet = self.hasDroppedPinSheet && !(place||you||set||con);
  self.sheet.hidden=!(place||you||set||con||pinSheet);
  self.tabBar.hidden=place||you||set||con||pinSheet;
  self.placesPill.hidden=!self.sheet.hidden || showRes;
  if(self.lastPlacesCount == 0 && newMarkers.count){
    self.lastPlacesCount = (NSInteger)newMarkers.count;
    [self.placesPill setTitle:[NSString stringWithFormat:@"%lu places in view", (unsigned long)newMarkers.count] forState:UIControlStateNormal];
  }
  for(UIView*v in self.sheetStack.arrangedSubviews){[self.sheetStack removeArrangedSubview:v];[v removeFromSuperview];}
  if(set){
    [self.sheetStack addArrangedSubview:[self label:@"Settings" size:24 weight:UIFontWeightBold]];
    [self populateSettingsStack:self.sheetStack isModal:NO];
  } else if(pinSheet){
    [self.sheetStack addArrangedSubview:[self label:(self.droppedTitle ?: @"Dropped Pin") size:22 weight:UIFontWeightBold]];
    UILabel *sub = [self label:(self.droppedSub ?: @"") size:13 weight:UIFontWeightRegular];
    sub.textColor = UIColor.secondaryLabelColor;
    [self.sheetStack addArrangedSubview:sub];
    UIStackView *row = [UIStackView new]; row.distribution = UIStackViewDistributionFillEqually; row.spacing = 8;
    [row addArrangedSubview:[self primaryButton:@"Directions" action:@selector(droppedPinDirections:) color:UIColor.systemBlueColor]];
    [row addArrangedSubview:[self button:@"Copy Coords" action:@selector(droppedPinCopy:)]];
    [row addArrangedSubview:[self button:@"Close" action:@selector(closeSheet:)]];
    [self.sheetStack addArrangedSubview:row];
  } else if(place){
    self.selectedID=DMStr(p[@"id"]);
    self.expanded=[DMStr(ps[@"detent"]) isEqual:@"expanded"];
    [self.sheetStack addArrangedSubview:[self label:DMStr(p[@"name"]) size:24 weight:UIFontWeightBold]];
    NSDictionary*r=ps[@"rating_summary"];
    NSString *cat = DMStr(p[@"category_group"]).length ? DMStr(p[@"category_group"]) : DMStr(p[@"category"]);
    NSString *subLine = [r[@"count"] integerValue]
      ? [NSString stringWithFormat:@"★ %.1f (%@) · %@", [r[@"average"] doubleValue], r[@"count"], cat]
      : (cat.length ? cat : @"Place");
    UILabel *subLbl = [self label:subLine size:14 weight:UIFontWeightMedium];
    subLbl.textColor = UIColor.secondaryLabelColor;
    [self.sheetStack addArrangedSubview:subLbl];

    UIStackView*a=[UIStackView new];a.distribution=UIStackViewDistributionFillEqually;a.spacing=7;
    for(NSString*t in @[@"Directions",@"Share",([ps[@"saved"] boolValue]?@"Saved":@"Save"),@"Contribute"]){
      UIButton*b = [t isEqual:@"Directions"] ? [self primaryButton:t action:@selector(placeAction:) color:UIColor.systemBlueColor] : [self button:t action:@selector(placeAction:)];
      b.titleLabel.font = [UIFont systemFontOfSize:13 weight:UIFontWeightSemibold];
      b.titleLabel.adjustsFontSizeToFitWidth = YES;
      b.titleLabel.minimumScaleFactor = 0.72;
      b.contentEdgeInsets = UIEdgeInsetsMake(9, 6, 9, 6);
      [a addArrangedSubview:b];
    }
    [self.sheetStack addArrangedSubview:a];

    UISegmentedControl *subTabs = [[UISegmentedControl alloc] initWithItems:@[@"Overview",@"Reviews",@"Photos",@"About"]];
    subTabs.selectedSegmentIndex = MAX(0, MIN(3, self.placeTabIndex));
    [subTabs addTarget:self action:@selector(placeSubTabChanged:) forControlEvents:UIControlEventValueChanged];
    [self.sheetStack addArrangedSubview:subTabs];

    NSArray*rows=ps[@"contributions"]?:@[];
    if(self.placeTabIndex == 0){
      UIStackView *infoStack = nil;
      UIView *infoCard = [self cardViewWithStack:&infoStack];
      if(DMStr(p[@"address"]).length) [infoStack addArrangedSubview:[self label:[@"Address: " stringByAppendingString:DMStr(p[@"address"])] size:14 weight:UIFontWeightRegular]];
      if([ps[@"distance_meters"] respondsToSelector:@selector(doubleValue)]){
        NSString *distStr = [self formatDistanceMeters:[ps[@"distance_meters"] doubleValue]];
        [infoStack addArrangedSubview:[self label:[NSString stringWithFormat:@"%@ · %@ min walk · %@ min drive", distStr, ps[@"walk_minutes"], ps[@"drive_minutes"]] size:14 weight:UIFontWeightMedium]];
      }
      if(DMStr(p[@"phone"]).length) [infoStack addArrangedSubview:[self button:[@"Call " stringByAppendingString:DMStr(p[@"phone"])] action:@selector(contactPlace:)]];
      if(DMStr(p[@"website"]).length) [infoStack addArrangedSubview:[self button:@"Open Website" action:@selector(contactPlace:)]];
      [self.sheetStack addArrangedSubview:infoCard];
    } else if(self.placeTabIndex == 1){
      UIStackView *revStack = nil;
      UIView *revCard = [self cardViewWithStack:&revStack];
      [revStack addArrangedSubview:[self label:@"Reviews · 5 ATLS per review (ASA 3804567837)" size:14 weight:UIFontWeightSemibold]];
      BOOL connected = [DMStr(wtop[@"mode"]) isEqual:@"connected"] && DMStr(wtop[@"address"]).length > 0;
      if(!connected){
        UIButton *pera = [self button:@"Connect Pera Wallet to Review (5 ATLS)" action:@selector(walletConnectPera:)];
        pera.backgroundColor = UIColor.systemYellowColor;
        [revStack addArrangedSubview:pera];
      } else {
        UIStackView *stars = [UIStackView new]; stars.distribution = UIStackViewDistributionFillEqually; stars.spacing = 4;
        for(int s=1; s<=5; s++){
          UIButton *sb = [self button:(s <= self.draftRating ? @"★" : @"☆") action:@selector(pickDraftStar:)];
          sb.tag = s;
          [sb setTitleColor:(s <= self.draftRating ? UIColor.systemOrangeColor : UIColor.tertiaryLabelColor) forState:UIControlStateNormal];
          sb.contentEdgeInsets = UIEdgeInsetsMake(6,4,6,4);
          [stars addArrangedSubview:sb];
        }
        [revStack addArrangedSubview:stars];
        [revStack addArrangedSubview:[self primaryButton:@"Write & Post Review (5 ATLS)" action:@selector(writePlaceReview:) color:UIColor.systemBlueColor]];
      }
      if(!rows.count) [revStack addArrangedSubview:[self label:@"No reviews yet. Be the first to review!" size:14 weight:UIFontWeightRegular]];
      for(NSDictionary*x in rows){
        NSString *line = [NSString stringWithFormat:@"★ %@ · %@", x[@"rating"]?:@"", DMStr(x[@"text"])];
        [revStack addArrangedSubview:[self label:line size:14 weight:UIFontWeightRegular]];
      }
      [self.sheetStack addArrangedSubview:revCard];
    } else if(self.placeTabIndex == 2){
      UIStackView *pStack = nil; UIView *pCard = [self cardViewWithStack:&pStack];
      [pStack addArrangedSubview:[self label:@"Place Photos" size:16 weight:UIFontWeightBold]];
      [pStack addArrangedSubview:[self primaryButton:@"Add a Photo" action:@selector(addPlacePhoto:) color:UIColor.systemBlueColor]];
      [self.sheetStack addArrangedSubview:pCard];
    } else {
      UIStackView *aStack = nil; UIView *aCard = [self cardViewWithStack:&aStack];
      [aStack addArrangedSubview:[self label:[NSString stringWithFormat:@"Category: %@", cat.length ? cat : @"General"] size:14 weight:UIFontWeightMedium]];
      [aStack addArrangedSubview:[self label:[NSString stringWithFormat:@"Datom ID: %@", DMStr(p[@"id"])] size:12 weight:UIFontWeightRegular]];
      [aStack addArrangedSubview:[self label:[NSString stringWithFormat:@"Coords: %.5f, %.5f", [p[@"lat"] doubleValue], [(p[@"lng"]?:p[@"lon"]) doubleValue]] size:13 weight:UIFontWeightRegular]];
      [self.sheetStack addArrangedSubview:aCard];
    }
    [self.sheetStack addArrangedSubview:[self button:@"Close" action:@selector(closeSheet:)]];
  } else if(you){
    NSDictionary *w = [ys[@"wallet"] isKindOfClass:NSDictionary.class] ? ys[@"wallet"] : @{};
    NSDictionary *prof = [w[@"profile"] isKindOfClass:NSDictionary.class] ? w[@"profile"] : @{};
    NSDictionary *st = [m[@"settings"] isKindOfClass:NSDictionary.class] ? m[@"settings"] : @{};
    BOOL showAtls = st[@"show_atls_badge"] ? [st[@"show_atls_badge"] boolValue] : YES;
    NSString *mode = DMStr(w[@"mode"]);
    NSString *addr = DMStr(w[@"address"]);
    NSString *pname = DMStr(prof[@"name"]);
    BOOL connected = [mode isEqual:@"connected"] && addr.length > 0;

    UIStackView *hdrStack = nil;
    UIView *hdrCard = [self cardViewWithStack:&hdrStack];
    UIStackView *hero = [UIStackView new];
    hero.axis = UILayoutConstraintAxisHorizontal;
    hero.alignment = UIStackViewAlignmentCenter;
    hero.spacing = 14;
    [hero addArrangedSubview:[self avatarViewWithProfile:prof connected:connected size:60]];
    UIStackView *meta = [UIStackView new];
    meta.axis = UILayoutConstraintAxisVertical;
    meta.spacing = 4;
    [meta addArrangedSubview:[self label:(pname.length ? pname : @"You & Pera Wallet") size:20 weight:UIFontWeightBold]];
    [meta addArrangedSubview:[self label:(connected ? [NSString stringWithFormat:@"%@...%@", [addr substringToIndex:6], [addr substringFromIndex:addr.length-6]] : @"Guest mode") size:13 weight:UIFontWeightMedium]];
    [hero addArrangedSubview:meta];
    [hdrStack addArrangedSubview:hero];

    NSDictionary *bals = [w[@"balances"] isKindOfClass:NSDictionary.class] ? w[@"balances"] : @{};
    NSString *atlsStr = [bals[@"atls"] respondsToSelector:@selector(longLongValue)] ? [NSString stringWithFormat:@"%lld ATLS", [bals[@"atls"] longLongValue]] : @"— ATLS";
    NSString *algoStr = [bals[@"algo"] respondsToSelector:@selector(doubleValue)] ? [NSString stringWithFormat:@"%.4f ALGO", [bals[@"algo"] doubleValue]] : @"— ALGO";
    if(showAtls){
      UILabel *balLbl = [self pillLabel:[NSString stringWithFormat:@"%@ · %@ · ASA 3804567837", atlsStr, algoStr]
                                     bg:[UIColor.systemBlueColor colorWithAlphaComponent:0.12]
                                     fg:UIColor.systemBlueColor];
      [hdrStack addArrangedSubview:balLbl];
    }
    [self.sheetStack addArrangedSubview:hdrCard];
    if(connected && !([bals[@"atls"] respondsToSelector:@selector(longLongValue)])) [self fetchAlgoBalances:addr];
    NSArray *verrs = [ys[@"validation_errors"] isKindOfClass:NSArray.class] ? ys[@"validation_errors"] : @[];
    for(id err in verrs){
      UILabel *el = [self label:DMStr(err) size:13 weight:UIFontWeightMedium];
      el.textColor = UIColor.systemRedColor;
      [self.sheetStack addArrangedSubview:el];
    }
    if(connected){
      UIStackView *wb = [UIStackView new]; wb.distribution = UIStackViewDistributionFillEqually; wb.spacing = 8;
      [wb addArrangedSubview:[self primaryButton:@"Refresh ATLS" action:@selector(refreshATLSBalance:) color:UIColor.systemBlueColor]];
      UIButton *disc = [self button:@"Disconnect" action:@selector(walletDisconnect:)];
      [disc setTitleColor:UIColor.systemRedColor forState:UIControlStateNormal];
      [wb addArrangedSubview:disc];
      [self.sheetStack addArrangedSubview:wb];
    } else {
      UIButton *peraBtn = [self button:@"Connect Pera Algo Wallet" action:@selector(walletConnectPera:)];
      peraBtn.backgroundColor = UIColor.systemYellowColor;
      [self.sheetStack addArrangedSubview:peraBtn];
      [self.sheetStack addArrangedSubview:[self button:@"Enter Algorand Address" action:@selector(walletEnterAddress:)]];
    }
    UIStackView *profRow = [UIStackView new]; profRow.distribution = UIStackViewDistributionFillEqually; profRow.spacing = 8;
    [profRow addArrangedSubview:[self button:@"Edit Name" action:@selector(walletEditName:)]];
    [profRow addArrangedSubview:[self button:@"Change Picture" action:@selector(pickProfilePhoto:)]];
    [self.sheetStack addArrangedSubview:profRow];

    NSDictionary *stats = [ys[@"user_stats"] isKindOfClass:NSDictionary.class] ? ys[@"user_stats"] : @{};
    UIStackView *dataStack = nil;
    UIView *dataCard = [self cardViewWithStack:&dataStack];
    [dataStack addArrangedSubview:[self label:@"Your Data & Saved Places" size:17 weight:UIFontWeightBold]];
    [dataStack addArrangedSubview:[self label:[NSString stringWithFormat:@"%@ saved · %@ recent · %@ contributions", stats[@"saved"]?:@0, stats[@"recent"]?:@0, stats[@"contributions"]?:@0] size:13 weight:UIFontWeightMedium]];
    NSArray *saved=ys[@"saved_places"]?:@[];
    if(!saved.count)[dataStack addArrangedSubview:[self label:@"No saved places yet." size:14 weight:UIFontWeightRegular]];
    for(NSDictionary *sp in saved)[dataStack addArrangedSubview:[self label:DMStr(sp[@"name"]) size:15 weight:UIFontWeightMedium]];
    UIStackView *dRow = [UIStackView new]; dRow.distribution = UIStackViewDistributionFillEqually; dRow.spacing = 8;
    [dRow addArrangedSubview:[self button:@"Export Datoms" action:@selector(exportUserDatoms:)]];
    UIButton *clr = [self button:@"Clear Data" action:@selector(clearUserData:)];
    [clr setTitleColor:UIColor.systemRedColor forState:UIControlStateNormal];
    [dRow addArrangedSubview:clr];
    [dataStack addArrangedSubview:dRow];
    [self.sheetStack addArrangedSubview:dataCard];

    UIStackView *footRow = [UIStackView new]; footRow.distribution = UIStackViewDistributionFillEqually; footRow.spacing = 8;
    [footRow addArrangedSubview:[self primaryButton:@"Settings" action:@selector(openSettings:) color:UIColor.systemBlueColor]];
    [footRow addArrangedSubview:[self button:@"Close" action:@selector(closeSheet:)]];
    [self.sheetStack addArrangedSubview:footRow];
  } else if(con){
    [self.sheetStack addArrangedSubview:[self label:@"Contribute" size:24 weight:UIFontWeightBold]];
    UIStackView *conStack = nil;
    UIView *conCard = [self cardViewWithStack:&conStack];
    [conStack addArrangedSubview:[self label:@"Sync public map data (50 mi / 100 mi radius) to datom.maps on sol." size:14 weight:UIFontWeightRegular]];
    UIStackView *rad=[UIStackView new];rad.distribution=UIStackViewDistributionFillEqually;rad.spacing=8;
    [rad addArrangedSubview:[self primaryButton:@"Contribute 50 mi" action:@selector(contributeRadius:) color:UIColor.systemBlueColor]];
    [rad addArrangedSubview:[self primaryButton:@"Contribute 100 mi" action:@selector(contributeRadius:) color:UIColor.systemIndigoColor]];
    [conStack addArrangedSubview:rad];
    [self.sheetStack addArrangedSubview:conCard];
    for(NSString*t in @[@"Rate",@"Write review",@"Add photo",@"Submit",@"Close"]){
      UIButton *cb = [t isEqual:@"Submit"] ? [self primaryButton:t action:@selector(contributeAction:) color:UIColor.systemGreenColor] : [self button:t action:@selector(contributeAction:)];
      [self.sheetStack addArrangedSubview:cb];
    }
  }
}
- (void)placeSubTabChanged:(UISegmentedControl*)seg{
  [self hapticTap];
  self.placeTabIndex = seg.selectedSegmentIndex;
  [self render:self.model ?: @{}];
}
- (void)pickDraftStar:(UIButton*)b{
  [self hapticTap];
  self.draftRating = b.tag;
  [self render:self.model ?: @{}];
}
- (void)writePlaceReview:(id)x{
  if(self.draftRating < 1){ [self showToast:@"Select a star rating first"]; return; }
  UIAlertController *a = [UIAlertController alertControllerWithTitle:@"Post Review (5 ATLS)" message:@"Payments route to 57NTVF...3734" preferredStyle:UIAlertControllerStyleAlert];
  [a addTextFieldWithConfigurationHandler:^(UITextField *f){ f.placeholder = @"Share your experience…"; }];
  [a addAction:[UIAlertAction actionWithTitle:@"Post (5 ATLS)" style:UIAlertActionStyleDefault handler:^(UIAlertAction *act){
    NSString *txt = a.textFields.firstObject.text ?: @"";
    DMEvent(@"rating", @{@"value": @(self.draftRating)});
    DMEvent(@"review", @{@"value": txt});
    DMEvent(@"submit-contribution", @{});
    self.draftRating = 0;
  }]];
  [a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
  [self presentViewController:a animated:YES completion:nil];
}
- (void)addPlacePhoto:(id)x{ DMEvent(@"pick-photo", @{}); }
- (void)droppedPinDirections:(id)x{
  [self openDirectionsTo:self.droppedCoord name:self.droppedTitle mode:@"driving"];
}
- (void)droppedPinCopy:(id)x{
  UIPasteboard.generalPasteboard.string = [NSString stringWithFormat:@"%.6f,%.6f", self.droppedCoord.latitude, self.droppedCoord.longitude];
  [self showToast:@"Coordinates copied"];
}
- (void)closeSheet:(id)x{
  self.localSettingsOpen=NO;
  self.hasDroppedPinSheet=NO;
  [self.map setDroppedPin:CLLocationCoordinate2DMake(0,0) visible:NO];
  if(DMDispatchFn){
    if(self.selectedID.length) DMEvent(@"dismiss-place",@{});
    else DMEvent(@"tab",@{@"value":@"explore"});
  }
  else [self render:self.model ?: @{}];
}
- (void)placeAction:(UIButton*)b{
  NSString *t = b.currentTitle ?: @"";
  if([t isEqual:@"Directions"]){
    NSDictionary *p = self.model[@"place_sheet"][@"place"];
    if([p isKindOfClass:NSDictionary.class] && p[@"lat"] && (p[@"lng"] || p[@"lon"])){
      [self openDirectionsTo:CLLocationCoordinate2DMake([p[@"lat"] doubleValue], [(p[@"lng"]?:p[@"lon"]) doubleValue]) name:DMStr(p[@"name"]) mode:@"driving"];
    } else {
      DMEvent(@"open-directions",@{@"id":self.selectedID?:@""});
    }
  }
  else if([t isEqual:@"Share"])DMEvent(@"share",@{@"id":self.selectedID?:@""});
  else if([t isEqual:@"Contribute"])DMEvent(@"tab",@{@"value":@"contribute"});
  else if([t isEqual:@"Save"]||[t isEqual:@"Saved"]){
    DMEvent(@"toggle-save",@{@"id":self.selectedID?:@""});
  }
}
- (void)syncCameraNow{
  [self queryGlobal:@""];
}
- (ASPresentationAnchor)presentationAnchorForWebAuthenticationSession:(ASWebAuthenticationSession *)session{return self.view.window;}
- (void)fetchAlgoBalances:(NSString*)addr{
  if(!addr.length)return;
  NSURL *u=[NSURL URLWithString:[NSString stringWithFormat:@"https://mainnet-api.algonode.cloud/v2/accounts/%@", addr]];
  [[NSURLSession.sharedSession dataTaskWithURL:u completionHandler:^(NSData *d, NSURLResponse *r, NSError *e){
    if(e||!d)return;
    NSDictionary *j=[NSJSONSerialization JSONObjectWithData:d options:0 error:nil];
    if(![j isKindOfClass:NSDictionary.class])return;
    double algo=[j[@"amount"] doubleValue]/1000000.0;
    long long atls=0;
    NSArray *assets=[j[@"assets"] isKindOfClass:NSArray.class]?j[@"assets"]:@[];
    for(NSDictionary *a in assets){
      if([a[@"asset-id"] longLongValue]==3804567837LL){ atls=[a[@"amount"] longLongValue]; break; }
    }
    DMLog(@"ATLS balance=%lld ALGO=%.4f", atls, algo);
    dispatch_async(dispatch_get_main_queue(),^{
      DMEvent(@"wallet-balances",@{@"algo":@(algo),@"atls":@(atls)});
    });
  }] resume];
}
- (void)refreshATLSBalance:(id)x{
  NSString *addr=DMStr(self.model[@"you_sheet"][@"wallet"][@"address"]);
  if(addr.length)[self fetchAlgoBalances:addr];
}
- (void)walletConnectPera:(id)x{
  NSURL *authURL=[NSURL URLWithString:@"https://68.183.229.229:8791/auth/pera?callback=datom-maps%3A%2F%2Fpera-callback"];
  DMLog(@"starting ASWebAuthenticationSession for Pera Wallet");
  __weak typeof(self) weakSelf = self;
  self.authSession=[[ASWebAuthenticationSession alloc] initWithURL:authURL callbackURLScheme:@"datom-maps" completionHandler:^(NSURL *callbackURL, NSError *error) {
    if(error){ DMLog(@"Pera auth error: %@", error.localizedDescription); return; }
    if(!callbackURL) return;
    NSURLComponents *c=[NSURLComponents componentsWithURL:callbackURL resolvingAgainstBaseURL:NO];
    NSString *addr=nil;
    for(NSURLQueryItem *qi in c.queryItems){ if([qi.name isEqual:@"address"]&&qi.value.length) addr=qi.value; }
    DMLog(@"Pera auth callback addr=%@", addr);
    if(addr.length){
      dispatch_async(dispatch_get_main_queue(),^{
        __strong typeof(weakSelf) s=weakSelf;
        if(s){
          DMEvent(@"wallet-connect-address",@{@"address":addr,@"method":@"pera"});
          [s fetchAlgoBalances:addr];
        }
      });
    }
  }];
  self.authSession.presentationContextProvider=self;
  self.authSession.prefersEphemeralWebBrowserSession=NO;
  [self.authSession start];
}
- (void)walletDisconnect:(id)x{DMEvent(@"wallet-disconnect",@{});}
- (void)exportUserDatoms:(id)x{DMEvent(@"export-user-data",@{});}
- (void)walletEnterAddress:(id)x{
  UIAlertController *a=[UIAlertController alertControllerWithTitle:@"Connect Algorand Wallet" message:@"Paste your 58-character Pera / Algorand address" preferredStyle:UIAlertControllerStyleAlert];
  [a addTextFieldWithConfigurationHandler:^(UITextField *f){f.placeholder=@"58-char Algorand address";f.autocapitalizationType=UITextAutocapitalizationTypeAllCharacters;}];
  [a addAction:[UIAlertAction actionWithTitle:@"Connect" style:UIAlertActionStyleDefault handler:^(UIAlertAction *act){
    NSString *addr = a.textFields.firstObject.text ?: @"";
    DMEvent(@"wallet-connect-address",@{@"address":addr,@"method":@"pera"});
    [self fetchAlgoBalances:addr];
  }]];
  [a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
  [self presentViewController:a animated:YES completion:nil];
}
- (void)walletEditName:(id)x{
  UIAlertController *a=[UIAlertController alertControllerWithTitle:@"Display Name" message:nil preferredStyle:UIAlertControllerStyleAlert];
  [a addTextFieldWithConfigurationHandler:^(UITextField *f){f.placeholder=@"Your name"; }];
  [a addAction:[UIAlertAction actionWithTitle:@"Save" style:UIAlertActionStyleDefault handler:^(UIAlertAction *act){
    DMEvent(@"profile-update",@{@"name":a.textFields.firstObject.text?:@""});
  }]];
  [a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
  [(self.presentedViewController ?: self) presentViewController:a animated:YES completion:nil];
}
- (void)clearUserData:(id)x{
  UIAlertController *a=[UIAlertController alertControllerWithTitle:@"Clear Local User Data?" message:@"Removes saved places, recent searches, contributions, and disconnects wallet." preferredStyle:UIAlertControllerStyleAlert];
  [a addAction:[UIAlertAction actionWithTitle:@"Clear" style:UIAlertActionStyleDestructive handler:^(UIAlertAction *act){DMEvent(@"clear-user-data",@{});}]];
  [a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
  [self presentViewController:a animated:YES completion:nil];
}
- (void)contributeRadius:(UIButton*)b{
  NSInteger miles = [(b.currentTitle ?: @"") containsString:@"100"] ? 100 : 50;
  CLLocationCoordinate2D c = self.map.centerCoordinate;
  NSDictionary *payload = @{@"lat": @(c.latitude), @"lon": @(c.longitude), @"radius_miles": @(miles), @"contributor": @"ios-uikit-osm"};
  NSData *body = [NSJSONSerialization dataWithJSONObject:payload options:0 error:nil];
  NSMutableURLRequest *req = [NSMutableURLRequest requestWithURL:[NSURL URLWithString:@"https://68.183.229.229:8791/contribute/radius"]];
  req.HTTPMethod = @"POST";
  [req setValue:@"application/json" forHTTPHeaderField:@"Content-Type"];
  req.HTTPBody = body;
  DMLog(@"contributeRadius %ld mi at %.4f,%.4f", (long)miles, c.latitude, c.longitude);
  [[NSURLSession.sharedSession dataTaskWithRequest:req completionHandler:^(NSData *d, NSURLResponse *r, NSError *e) {
    NSString *msg = e ? e.localizedDescription : @"";
    if (!e && d.length) {
      NSDictionary *res = [NSJSONSerialization JSONObjectWithData:d options:0 error:nil];
      if ([res isKindOfClass:NSDictionary.class]) {
        msg = [NSString stringWithFormat:@"Job %@ (%@)\nTiles: %@ total, %@ already in datoms, %@ queued",
               res[@"job_id"], res[@"status"], res[@"tiles_total"], res[@"tiles_already_in_datoms"],
               @([res[@"tiles_total"] integerValue] - [res[@"tiles_already_in_datoms"] integerValue])];
        NSString *job=[res[@"job_id"] description]; if(job.length){ dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY,0),^{ BOOL done=NO; while(!done){ [NSThread sleepForTimeInterval:2.5]; NSURL *u=[NSURL URLWithString:[NSString stringWithFormat:@"https://68.183.229.229:8791/contribute/status/%@",job]]; dispatch_semaphore_t sem=dispatch_semaphore_create(0); __block NSDictionary *status=nil; [[NSURLSession.sharedSession dataTaskWithURL:u completionHandler:^(NSData *sd,NSURLResponse *sr,NSError *se){if(sd)status=[NSJSONSerialization JSONObjectWithData:sd options:0 error:nil];dispatch_semaphore_signal(sem);}] resume]; dispatch_semaphore_wait(sem,DISPATCH_TIME_FOREVER); NSString *st=[status[@"status"] lowercaseString]; dispatch_async(dispatch_get_main_queue(),^{[self queryGlobal:@""];}); done=[@[@"complete",@"completed",@"failed",@"error"] containsObject:st?:@""]; } }); }
      }
    }
    DMLog(@"contributeRadius response: %@", msg);
    dispatch_async(dispatch_get_main_queue(), ^{
      UIAlertController *a = [UIAlertController alertControllerWithTitle:@"Global Datom Contribution" message:msg preferredStyle:UIAlertControllerStyleAlert];
      [a addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
      [self presentViewController:a animated:YES completion:nil];
    });
  }] resume];
}
- (void)contributeAction:(UIButton*)b{NSString*t=b.currentTitle;if([t isEqual:@"Close"]){[self closeSheet:nil];return;}if([t isEqual:@"Add photo"]){DMEvent(@"pick-photo",@{});return;}UIAlertController*a=[UIAlertController alertControllerWithTitle:t message:nil preferredStyle:UIAlertControllerStyleAlert];[a addTextFieldWithConfigurationHandler:^(UITextField*f){f.placeholder=[t isEqual:@"Rate"]?@"Rating 1–5 stars":@"Your review";f.keyboardType=[t isEqual:@"Rate"]?UIKeyboardTypeNumberPad:UIKeyboardTypeDefault;}];[a addAction:[UIAlertAction actionWithTitle:@"Save" style:UIAlertActionStyleDefault handler:^(UIAlertAction*x){NSString*v=a.textFields.firstObject.text?:@"";if([t isEqual:@"Rate"])DMEvent(@"rating",@{@"value":@([v integerValue])});else{DMEvent(@"review",@{@"value":v});if([t isEqual:@"Submit"])DMEvent(@"submit-contribution",@{});}}]];[a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];[self presentViewController:a animated:YES completion:nil];}
- (void)picker:(PHPickerViewController*)p didFinishPicking:(NSArray<PHPickerResult*>*)results{
  BOOL forProfile = self.pickingProfilePhoto;
  self.pickingProfilePhoto = NO;
  [p dismissViewControllerAnimated:YES completion:nil];
  if(!results.count)return;
  [results.firstObject.itemProvider loadObjectOfClass:UIImage.class completionHandler:^(UIImage*i,NSError*e){
    if(!i||e)return;
    if(forProfile){
      CGFloat target = 256.0;
      CGFloat scale = MAX(target / i.size.width, target / i.size.height);
      CGSize drawSize = CGSizeMake(i.size.width * scale, i.size.height * scale);
      CGRect drawRect = CGRectMake((target - drawSize.width)/2.0, (target - drawSize.height)/2.0, drawSize.width, drawSize.height);
      UIGraphicsImageRenderer *ren = [[UIGraphicsImageRenderer alloc] initWithSize:CGSizeMake(target, target)];
      UIImage *thumb = [ren imageWithActions:^(UIGraphicsImageRendererContext *ctx){ [i drawInRect:drawRect]; }];
      NSData *d = UIImageJPEGRepresentation(thumb, 0.72);
      if(d && d.length < 280000){
        NSString *url = [@"data:image/jpeg;base64," stringByAppendingString:[d base64EncodedStringWithOptions:0]];
        dispatch_async(dispatch_get_main_queue(), ^{ DMEvent(@"profile-avatar", @{@"avatar": url}); });
      }
    } else {
      NSData*d=UIImageJPEGRepresentation(i,.8);
      if(d.length<900000){
        NSString *url = [@"data:image/jpeg;base64," stringByAppendingString:[d base64EncodedStringWithOptions:0]];
        dispatch_async(dispatch_get_main_queue(), ^{ DMEvent(@"photo",@{@"value":url}); });
      }
    }
  }];
}
@end

@implementation DMAppDelegate
- (BOOL)application:(UIApplication*)app didFinishLaunchingWithOptions:(NSDictionary*)opts{
  NSSetUncaughtExceptionHandler(&DMUncaughtException);
  DMLog(@"didFinishLaunchingWithOptions");
  self.window=[[UIWindow alloc]initWithFrame:UIScreen.mainScreen.bounds];
  self.window.backgroundColor=[UIColor colorWithRed:.91 green:.93 blue:.91 alpha:1];
  self.root=[DMRoot new];
  self.window.rootViewController=self.root;
  [self.window makeKeyAndVisible];
  NSURL*c=[NSBundle.mainBundle URLForResource:@"places" withExtension:@"json"],*s=[NSBundle.mainBundle URLForResource:@"search" withExtension:@"edn"];
  NSString*d=[NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory,NSUserDomainMask,YES).firstObject stringByAppendingPathComponent:@"DatomMaps"];
  [[NSFileManager defaultManager]createDirectoryAtPath:d withIntermediateDirectories:YES attributes:nil error:nil];
  DMLog(@"bundle places=%@ search=%@ initFn=%p", c.path, s.path, DMInitFn);
  if(c&&s&&DMInitFn){
    NSString *cp = [c.path copy], *sp = [s.path copy], *dp = [d copy];
    dispatch_async(dispatch_get_main_queue(), ^{
      int rc = DMInitFn(cp.UTF8String, sp.UTF8String, dp.UTF8String);
      DMLog(@"DMInitFn rc=%d", rc);
    });
  }
  return YES;
}
- (void)applicationDidBecomeActive:(UIApplication*)app{
  DMLog(@"applicationDidBecomeActive");
  dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0.35 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{
    [self.root triggerStartupLocation];
  });
}
- (BOOL)application:(UIApplication*)app openURL:(NSURL*)url options:(NSDictionary*)opts{
  if([url.scheme isEqual:@"datom-maps"]){
    NSURLComponents *c=[NSURLComponents componentsWithURL:url resolvingAgainstBaseURL:NO];
    for(NSURLQueryItem *qi in c.queryItems){
      if([qi.name isEqual:@"address"]&&qi.value.length){DMEvent(@"wallet-connect-address",@{@"address":qi.value,@"method":@"pera"});return YES;}
    }
    NSString*p=url.host.length?[@"/maps" stringByAppendingString:url.path?:@""]:url.path?:@"";
    DMEvent(@"deep-link",@{@"value":p});
  }
  return YES;
}
- (BOOL)application:(UIApplication*)app continueUserActivity:(NSUserActivity*)activity restorationHandler:(void(^)(NSArray<id<UIUserActivityRestoring>>*))handler{if(activity.webpageURL)DMEvent(@"deep-link",@{@"value":activity.webpageURL.absoluteString});return YES;}
@end

DM_EXPORT int datom_maps_app_main(void){
  DMLog(@"datom_maps_app_main starting");
  @autoreleasepool{
    static char *argv[] = {"DatomMaps", NULL};
    return UIApplicationMain(1, argv, nil, NSStringFromClass(DMAppDelegate.class));
  }
}
