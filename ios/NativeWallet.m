// ARC; iOS 15+. UIKit presents the Jolt view; URLSession, Keychain and
// CommonCrypto implement platform effects. No wallet identity/signing is faked.
#import <UIKit/UIKit.h>
#import <Security/Security.h>
#import <CommonCrypto/CommonDigest.h>
#import <string.h>
#import <stdio.h>

#define EXPORT __attribute__((visibility("default")))
static void (*WalletHandler)(const char *, const char *);

EXPORT void datom_maps_set_wallet_handler(void (*handler)(const char *, const char *)) {
    if (NSThread.isMainThread) WalletHandler = handler;
}

static unsigned DMWNibble(char c) {
    if (c >= '0' && c <= '9') return (unsigned)(c - '0');
    if (c >= 'a' && c <= 'f') return (unsigned)(c - 'a' + 10);
    return 16;
}

// SHA-512/256 is SHA-512 with the FIPS 180-4 section 5.3.6.2 IV and
// a 256-bit digest. Algorand uses the last four bytes of that digest.
EXPORT const char *datom_maps_wallet_checksum(const char *hex) {
    if (!NSThread.isMainThread || !hex || strlen(hex) != 64) return NULL;
    unsigned char key[32], digest[CC_SHA512_DIGEST_LENGTH];
    for (size_t i = 0; i < sizeof key; i++) {
        unsigned h = DMWNibble(hex[2*i]), l = DMWNibble(hex[2*i+1]);
        if (h > 15 || l > 15) return NULL;
        key[i] = (unsigned char)(16*h + l);
    }
    const CC_LONG64 iv[8] = {
        0x22312194FC2BF72CULL, 0x9F555FA3C84C64C2ULL, 0x2393B86B6F53B151ULL,
        0x963877195940EABDULL, 0x96283EE2A88EFFE3ULL, 0xBE5E1E2553863992ULL,
        0x2B0199FC2C85B8AAULL, 0x0EB72DDC81C52CA2ULL
    };
    CC_SHA512_CTX ctx;
    if (!CC_SHA512_Init(&ctx)) return NULL;
    memcpy(ctx.hash, iv, sizeof iv);
    if (!CC_SHA512_Update(&ctx, key, sizeof key) || !CC_SHA512_Final(digest, &ctx)) return NULL;
    static char result[9];
    snprintf(result, sizeof result, "%02x%02x%02x%02x", (unsigned)digest[28], (unsigned)digest[29],
             (unsigned)digest[30], (unsigned)digest[31]);
    return result;
}

static NSString *DMWText(id object) {
    return [object isKindOfClass:NSString.class] ? object : nil;
}
static NSDictionary *DMWDict(id object) {
    return [object isKindOfClass:NSDictionary.class] ? object : nil;
}
static NSString *DMWOrigin(void) {
    NSString *value = DMWText([NSBundle.mainBundle objectForInfoDictionaryKey:@"DatomMapsAPIOrigin"]);
    NSURLComponents *parts = value.length ? [NSURLComponents componentsWithString:value] : nil;
    if (![parts.scheme.lowercaseString isEqualToString:@"https"] || !parts.host.length ||
        parts.user || parts.password || parts.percentEncodedQuery || parts.percentEncodedFragment ||
        (parts.percentEncodedPath.length && ![parts.percentEncodedPath isEqualToString:@"/"]) ||
        (parts.port && (parts.port.integerValue < 1 || parts.port.integerValue > 65535))) return nil;
    parts.scheme = @"https";
    parts.host = parts.host.lowercaseString;
    parts.path = @"";
    if (parts.port.integerValue == 443) parts.port = nil;
    return parts.URL.absoluteString;
}
static NSDictionary *DMWKey(NSString *origin) {
    return @{(__bridge id)kSecClass: (__bridge id)kSecClassGenericPassword,
             (__bridge id)kSecAttrService: @"datom.maps.wallet-session",
             (__bridge id)kSecAttrAccount: origin};
}
static NSString *DMWReadToken(NSString *origin, OSStatus *status) {
    NSMutableDictionary *query = [DMWKey(origin) mutableCopy];
    query[(__bridge id)kSecReturnData] = @YES;
    CFTypeRef value = NULL;
    *status = SecItemCopyMatching((__bridge CFDictionaryRef)query, &value);
    NSData *data = CFBridgingRelease(value);
    return data ? [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding] : nil;
}

@interface DMWNoRedirect : NSObject <NSURLSessionTaskDelegate>
@end
@implementation DMWNoRedirect
- (void)URLSession:(NSURLSession *)session task:(NSURLSessionTask *)task
 willPerformHTTPRedirection:(NSHTTPURLResponse *)response newRequest:(NSURLRequest *)request
 completionHandler:(void (^)(NSURLRequest *))completionHandler {
    completionHandler(nil);
}
@end

@interface DMWController : UIViewController
@property(nonatomic, strong) UIStackView *rows;
@property(nonatomic, copy) NSString *origin;
@property(nonatomic, copy) NSDictionary *model;
@property(nonatomic, strong) NSURLSession *session;
@property(nonatomic) BOOL closed;
- (void)emit:(NSString *)event payload:(NSDictionary *)payload;
- (void)render:(NSDictionary *)model;
- (void)perform:(NSDictionary *)effect;
@end
static __weak DMWController *ActiveWallet;
static BOOL WaitingForWalletView;

EXPORT void datom_maps_wallet_view(const char *utf8) {
    if (!NSThread.isMainThread || !WaitingForWalletView || !utf8) return;
    DMWController *wallet = ActiveWallet;
    if (!wallet) return;
    NSData *data = [NSData dataWithBytes:utf8 length:strlen(utf8)];
    NSDictionary *envelope = DMWDict([NSJSONSerialization JSONObjectWithData:data options:0 error:NULL]);
    NSDictionary *view = DMWDict(envelope[@"view"]), *effect = DMWDict(envelope[@"effect"]);
    if (view) [wallet render:view];
    if (effect) dispatch_async(dispatch_get_main_queue(), ^{ if (!wallet.closed) [wallet perform:effect]; });
}

@implementation DMWController
- (void)viewDidLoad {
    [super viewDidLoad];
    self.title = @"Wallet";
    self.view.backgroundColor = UIColor.systemBackgroundColor;
    self.navigationItem.rightBarButtonItem = [[UIBarButtonItem alloc]
        initWithBarButtonSystemItem:UIBarButtonSystemItemDone target:self action:@selector(closeWallet)];
    UIScrollView *scroll = [UIScrollView new];
    scroll.translatesAutoresizingMaskIntoConstraints = NO;
    self.rows = [UIStackView new];
    self.rows.axis = UILayoutConstraintAxisVertical;
    self.rows.spacing = 12;
    self.rows.translatesAutoresizingMaskIntoConstraints = NO;
    [self.view addSubview:scroll];
    [scroll addSubview:self.rows];
    UILayoutGuide *safe = self.view.safeAreaLayoutGuide;
    [NSLayoutConstraint activateConstraints:@[
        [scroll.topAnchor constraintEqualToAnchor:safe.topAnchor],
        [scroll.bottomAnchor constraintEqualToAnchor:safe.bottomAnchor],
        [scroll.leadingAnchor constraintEqualToAnchor:safe.leadingAnchor],
        [scroll.trailingAnchor constraintEqualToAnchor:safe.trailingAnchor],
        [self.rows.widthAnchor constraintEqualToAnchor:scroll.frameLayoutGuide.widthAnchor constant:-32],
        [self.rows.topAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.topAnchor constant:16],
        [self.rows.bottomAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.bottomAnchor constant:-16],
        [self.rows.leadingAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.leadingAnchor constant:16],
        [self.rows.trailingAnchor constraintEqualToAnchor:scroll.contentLayoutGuide.trailingAnchor constant:-16]
    ]];
    self.origin = DMWOrigin();
    if (!WalletHandler) {
        [self render:@{@"message": @"Wallet unavailable: Jolt is not connected."}];
        return;
    }
    NSMutableDictionary *input = [@{@"signing": @NO} mutableCopy];
    if (self.origin) {
        input[@"origin"] = self.origin;
        OSStatus status;
        input[@"token"] = DMWReadToken(self.origin, &status);
        if (status != errSecSuccess && status != errSecItemNotFound) input[@"storageError"] = @"Keychain unavailable";
    }
    [self emit:@"open" payload:input];
}
- (void)emit:(NSString *)event payload:(NSDictionary *)payload {
    if (!WalletHandler || WaitingForWalletView || ActiveWallet != self || self.closed) return;
    NSData *data = [NSJSONSerialization dataWithJSONObject:payload options:0 error:NULL];
    NSString *json = data ? [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding] : nil;
    if (!json) return;
    WaitingForWalletView = YES;
    WalletHandler(event.UTF8String, json.UTF8String);
    WaitingForWalletView = NO;
}
- (void)closeWallet {
    [self emit:@"close" payload:@{}];
    self.closed = YES;
    ActiveWallet = nil;
    [self.session invalidateAndCancel];
    [self dismissViewControllerAnimated:YES completion:nil];
}
- (void)label:(NSString *)text {
    if (!text.length) return;
    UILabel *label = [UILabel new];
    label.numberOfLines = 0;
    label.adjustsFontForContentSizeCategory = YES;
    label.font = [UIFont preferredFontForTextStyle:UIFontTextStyleBody];
    label.text = text;
    [self.rows addArrangedSubview:label];
}
- (void)button:(NSString *)title event:(NSString *)event {
    UIButton *button = [UIButton buttonWithType:UIButtonTypeSystem];
    [button setTitle:title forState:UIControlStateNormal];
    [button.heightAnchor constraintGreaterThanOrEqualToConstant:44].active = YES;
    __weak DMWController *weakSelf = self;
    [button addAction:[UIAction actionWithHandler:^(__kindof UIAction *action) {
        DMWController *wallet = weakSelf;
        if ([event isEqualToString:@"edit-profile"]) [wallet form:NO];
        else if ([event isEqualToString:@"edit-payment"]) [wallet form:YES];
        else [wallet emit:event payload:@{}];
    }] forControlEvents:UIControlEventTouchUpInside];
    [self.rows addArrangedSubview:button];
}
- (void)form:(BOOL)payment {
    UIAlertController *form = [UIAlertController alertControllerWithTitle:(payment ? @"Review ALGO payment" : @"Edit profile")
        message:nil preferredStyle:UIAlertControllerStyleAlert];
    NSArray *keys = payment ? @[@"to", @"amount", @"note"] : @[@"name"];
    NSArray *labels = payment ? @[@"Recipient address", @"Amount in ALGO", @"Note (optional)"] : @[@"Name"];
    for (NSUInteger i = 0; i < keys.count; i++) {
        [form addTextFieldWithConfigurationHandler:^(UITextField *field) {
            field.placeholder = labels[i];
            if (!payment) field.text = DMWText(self.model[@"profile"]);
            if (payment && i == 0) {
                field.autocorrectionType = UITextAutocorrectionTypeNo;
                field.autocapitalizationType = UITextAutocapitalizationTypeNone;
            }
            if (payment && i == 1) field.keyboardType = UIKeyboardTypeNumbersAndPunctuation;
        }];
    }
    [form addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
    __weak UIAlertController *weakForm = form;
    __weak DMWController *weakSelf = self;
    [form addAction:[UIAlertAction actionWithTitle:(payment ? @"Review" : @"Save") style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
        NSArray<UITextField *> *fields = weakForm.textFields;
        if (fields.count != keys.count) return;
        NSMutableDictionary *data = [NSMutableDictionary new];
        for (NSUInteger i = 0; i < keys.count; i++) data[keys[i]] = fields[i].text ?: @"";
        [weakSelf emit:(payment ? @"review" : @"profile") payload:data];
    }]];
    [self presentViewController:form animated:YES completion:nil];
}
- (void)render:(NSDictionary *)model {
    self.model = model;
    for (UIView *v in self.rows.arrangedSubviews) { [self.rows removeArrangedSubview:v]; [v removeFromSuperview]; }
    [self label:DMWText(model[@"message"])];
    [self label:DMWText(model[@"address"])];
    [self label:DMWText(model[@"profile"])];
    if (DMWText(model[@"receipt"])) [self label:[@"Transaction: " stringByAppendingString:model[@"receipt"]]];
    NSDictionary *account = DMWDict(model[@"account"]);
    if (account) {
        [self label:[NSString stringWithFormat:@"Balance: %@ ALGO", account[@"balance"]]];
        if ([account[@"warnings"] isKindOfClass:NSArray.class])
            for (id warning in account[@"warnings"]) [self label:DMWText(warning)];
        if ([account[@"transactions"] isKindOfClass:NSArray.class])
            for (id item in account[@"transactions"]) {
                NSDictionary *tx = DMWDict(item);
                if (tx) [self label:[NSString stringWithFormat:@"%@ · %@ ALGO\n%@\n%@",
                    DMWText(tx[@"type"]) ?: @"Transaction", tx[@"amount"] ?: @"—",
                    DMWText(tx[@"timestamp_iso"]) ?: @"", DMWText(tx[@"id"]) ?: @""]];
            }
    }
    NSString *phase = DMWText(model[@"phase"]);
    NSDictionary *review = DMWDict(model[@"review"]);
    if ([phase isEqualToString:@"review"] && review) {
        [self label:[NSString stringWithFormat:@"Recipient: %@\nAmount: %@ microALGO\nNote: %@",
            review[@"to"], review[@"micro"], review[@"note"]]];
        if ([model[@"canSign"] isEqual:@YES]) [self button:@"Request wallet signature" event:@"confirm"];
        else [self label:@"Native signing is unavailable. No payment was sent."];
        [self button:@"Back" event:@"cancel"];
    } else if ([phase isEqualToString:@"signed-out"]) {
        if ([model[@"canSign"] isEqual:@YES]) [self button:@"Connect Pera" event:@"connect"];
        else [self label:@"Pera pairing and signing are not available in this build."];
    } else if ([phase isEqualToString:@"restore-failed"]) {
        [self button:@"Retry" event:@"retry"];
        [self button:@"Sign out" event:@"logout"];
    } else if ([phase isEqualToString:@"ready"] || [phase isEqualToString:@"uncertain"]) {
        [self button:@"Load balance and transactions" event:@"account"];
        if ([phase isEqualToString:@"ready"]) {
            [self button:@"Edit profile" event:@"edit-profile"];
            [self button:@"Review payment" event:@"edit-payment"];
        }
        [self button:@"Sign out" event:@"logout"];
    } else if (phase.length && ![phase isEqualToString:@"unavailable"] && ![phase isEqualToString:@"closed"]) {
        [self label:@"Working…"];
    }
}
- (void)walletResponse:(id)identifier status:(NSInteger)status body:(NSDictionary *)body {
    [self emit:@"response" payload:@{@"id": identifier, @"status": @(status), @"body": body ?: @{}}];
}
- (void)perform:(NSDictionary *)effect {
    NSString *kind = DMWText(effect[@"kind"]);
    if ([kind isEqualToString:@"clear-token"]) {
        OSStatus status = self.origin ? SecItemDelete((__bridge CFDictionaryRef)DMWKey(self.origin)) : errSecItemNotFound;
        if (status != errSecSuccess && status != errSecItemNotFound)
            [self emit:@"clear-failed" payload:@{}];
        return;
    }
    id identifier = effect[@"id"];
    if (![identifier isKindOfClass:NSNumber.class]) return;
    if (![kind isEqualToString:@"http"]) {
        // No native pairing/signing adapter has passed a device handshake.
        [self emit:@"transport" payload:@{@"id": identifier, @"ok": @NO}];
        return;
    }
    NSString *path = DMWText(effect[@"path"]), *method = DMWText(effect[@"method"]);
    // Defense in depth: this binary cannot perform live challenge/verify,
    // payment build, or broadcast even if an unexpected effect arrives.
    BOOL allowed = ([path isEqualToString:@"/v1/me"] && [@[@"GET", @"PATCH"] containsObject:method ?: @""]) ||
        ([path isEqualToString:@"/v1/logout"] && [method isEqualToString:@"POST"]) ||
        ([path isEqualToString:@"/v1/wallet/account"] && [method isEqualToString:@"GET"]);
    NSString *bearer = DMWText(effect[@"bearer"]);
    if (!allowed || !self.origin || !bearer.length) { [self walletResponse:identifier status:0 body:nil]; return; }
    NSURL *url = [NSURL URLWithString:[self.origin stringByAppendingString:path]];
    if (!url) { [self walletResponse:identifier status:0 body:nil]; return; }
    NSMutableURLRequest *request = [NSMutableURLRequest requestWithURL:url cachePolicy:NSURLRequestReloadIgnoringLocalCacheData timeoutInterval:20];
    request.HTTPMethod = method;
    [request setValue:@"application/json" forHTTPHeaderField:@"Accept"];
    [request setValue:[@"Bearer " stringByAppendingString:bearer] forHTTPHeaderField:@"Authorization"];
    if (DMWDict(effect[@"body"])) {
        request.HTTPBody = [NSJSONSerialization dataWithJSONObject:effect[@"body"] options:0 error:NULL];
        if (!request.HTTPBody) { [self walletResponse:identifier status:0 body:nil]; return; }
        [request setValue:@"application/json" forHTTPHeaderField:@"Content-Type"];
    }
    if (!self.session) {
        NSURLSessionConfiguration *config = NSURLSessionConfiguration.ephemeralSessionConfiguration;
        config.HTTPShouldSetCookies = NO;
        config.HTTPCookieStorage = nil;
        config.URLCredentialStorage = nil;
        config.URLCache = nil;
        self.session = [NSURLSession sessionWithConfiguration:config delegate:[DMWNoRedirect new] delegateQueue:nil];
    }
    __weak DMWController *weakSelf = self;
    [[self.session dataTaskWithRequest:request completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSInteger status = !error && [response isKindOfClass:NSHTTPURLResponse.class] ? [(NSHTTPURLResponse *)response statusCode] : 0;
        NSDictionary *body = (data.length && data.length <= 1024*1024) ?
            DMWDict([NSJSONSerialization JSONObjectWithData:data options:0 error:NULL]) : nil;
        dispatch_async(dispatch_get_main_queue(), ^{ [weakSelf walletResponse:identifier status:status body:body]; });
    }] resume];
}
@end

EXPORT void datom_maps_show_wallet(UIViewController *presenter) {
    if (!NSThread.isMainThread || !presenter || presenter.presentedViewController || ActiveWallet) return;
    DMWController *wallet = [DMWController new];
    ActiveWallet = wallet;
    UINavigationController *navigation = [[UINavigationController alloc] initWithRootViewController:wallet];
    navigation.modalPresentationStyle = UIModalPresentationFullScreen;
    [presenter presentViewController:navigation animated:YES completion:nil];
}
