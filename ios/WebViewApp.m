// datom.maps iPhone shell: a full-screen WKWebView loading the live backend.
// Compile with ARC and an iOS 15+ deployment target; link UIKit, WebKit, Foundation.
// The backend URL is read from the Info.plist key "DatomMapsURL".

#import <UIKit/UIKit.h>
#import <WebKit/WebKit.h>

@interface DatomMapsAppDelegate : UIResponder <UIApplicationDelegate, WKUIDelegate, WKNavigationDelegate>
@property (nonatomic, strong) UIWindow *window;
@property (nonatomic, strong) WKWebView *webView;
@end

@implementation DatomMapsAppDelegate

- (BOOL)application:(UIApplication *)application didFinishLaunchingWithOptions:(NSDictionary *)launchOptions {
    self.window = [[UIWindow alloc] initWithFrame:[UIScreen mainScreen].bounds];
    self.window.backgroundColor = [UIColor whiteColor];

    WKWebViewConfiguration *configuration = [[WKWebViewConfiguration alloc] init];
    configuration.allowsInlineMediaPlayback = YES;

    self.webView = [[WKWebView alloc] initWithFrame:self.window.bounds configuration:configuration];
    self.webView.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    self.webView.navigationDelegate = self;
    self.webView.UIDelegate = self;
    self.webView.allowsBackForwardNavigationGestures = YES;

    UIViewController *controller = [[UIViewController alloc] init];
    controller.view = self.webView;
    self.window.rootViewController = controller;
    [self.window makeKeyAndVisible];

    [self loadDatomMaps];
    return YES;
}

- (void)loadDatomMaps {
    NSString *urlString = [[NSBundle mainBundle] objectForInfoDictionaryKey:@"DatomMapsURL"];
    if (urlString.length == 0) {
        urlString = @"https://68.183.229.229:8787/maps/";
    }
    NSURL *url = [NSURL URLWithString:urlString];
    if (url) {
        [self.webView loadRequest:[NSURLRequest requestWithURL:url]];
    }
}

#pragma mark - WKUIDelegate

// Grant geolocation when the page asks (e.g. "My Location"); the system still
// prompts the user once, driven by NSLocationWhenInUseUsageDescription.
- (void)webView:(WKWebView *)webView
    requestGeolocationPermissionForOrigin:(WKSecurityOrigin *)origin
    initiatedByFrame:(WKFrameInfo *)frame
    decisionHandler:(void (^)(WKPermissionDecision))decisionHandler {
    decisionHandler(WKPermissionDecisionGrant);
}

// Open target=_blank / window.open links in the same web view.
- (WKWebView *)webView:(WKWebView *)webView
    createWebViewWithConfiguration:(WKWebViewConfiguration *)configuration
    forNavigationAction:(WKNavigationAction *)navigationAction
    windowFeatures:(WKWindowFeatures *)windowFeatures {
    if (!navigationAction.targetFrame.isMainFrame) {
        [webView loadRequest:navigationAction.request];
    }
    return nil;
}

#pragma mark - WKNavigationDelegate

- (void)webView:(WKWebView *)webView
    didFailProvisionalNavigation:(WKNavigation *)navigation
    withError:(NSError *)error {
    if (error.code == NSURLErrorCancelled) return;
    NSString *message =
        @"<html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
        @"<style>body{font-family:-apple-system;color:#202124;text-align:center;padding:48px 24px}"
        @"button{font:600 16px -apple-system;color:#fff;background:#0b57d0;border:0;border-radius:12px;padding:12px 24px;margin-top:12px}</style></head>"
        @"<body><h2>Couldn't reach datom.maps</h2><p>Check your connection and try again.</p>"
        @"<button onclick='location.reload()'>Retry</button></body></html>";
    [self.webView loadHTMLString:message baseURL:nil];
}

@end

int main(int argc, char *argv[]) {
    @autoreleasepool {
        return UIApplicationMain(argc, argv, nil, NSStringFromClass([DatomMapsAppDelegate class]));
    }
}
