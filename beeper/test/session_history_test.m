// Starts more sessions at once than the session history holds (sessionHistorySize, 10 by default)
// and checks that none of them loses its logs, statistics or FFprobe output. Log and statistics
// callbacks find their session through the history, so an evicted session silently loses them.
// Run with beeper/test/run-ios-tests.sh.

#import <Foundation/Foundation.h>
#import <ffmpegkit/FFmpegKit.h>
#import <ffmpegkit/FFmpegKitConfig.h>
#import <ffmpegkit/FFprobeKit.h>

enum { SessionsPerKind = 24 };

static int failures = 0;

static void check(BOOL ok, NSString *what) {
    if (!ok) {
        failures++;
        printf("FAIL %s\n", [what UTF8String]);
    }
}

int main(int argc, const char *argv[]) {
    @autoreleasepool {
        NSString *dir = argc > 1 ? [NSString stringWithUTF8String:argv[1]] : NSTemporaryDirectory();
        [[NSFileManager defaultManager] createDirectoryAtPath:dir withIntermediateDirectories:YES attributes:nil error:nil];
        [FFmpegKitConfig setLogRedirectionStrategy:LogRedirectionStrategyNeverPrintLogs];
        printf("ffmpeg-kit %s, FFmpeg %s, session history size %d\n", [[FFmpegKitConfig getVersion] UTF8String], [[FFmpegKitConfig getFFmpegVersion] UTF8String], [FFmpegKitConfig getSessionHistorySize]);

        NSString *input = [dir stringByAppendingPathComponent:@"input.mov"];
        FFmpegSession *inputSession = [FFmpegKit executeWithArguments:@[ @"-y", @"-f", @"lavfi", @"-i", @"color=c=red:s=64x64:r=10:d=2", @"-c:v", @"mjpeg", input ]];
        if (![ReturnCode isSuccess:[inputSession getReturnCode]]) {
            printf("FAIL could not create the input: %s\n", [[inputSession getAllLogsAsString] UTF8String]);
            return 1;
        }

        dispatch_group_t group = dispatch_group_create();
        NSMutableArray *ffmpegSessions = [NSMutableArray array];
        NSMutableArray *ffprobeSessions = [NSMutableArray array];
        NSMutableArray *mediaInformationSessions = [NSMutableArray array];
        int statisticsCounts[SessionsPerKind];
        __block int *statistics = statisticsCounts;
        memset(statisticsCounts, 0, sizeof(statisticsCounts));
        NSLock *statisticsLock = [[NSLock alloc] init];

        for (int i = 0; i < SessionsPerKind; i++) {
            NSString *output = [dir stringByAppendingPathComponent:[NSString stringWithFormat:@"output%d.mov", i]];
            dispatch_group_enter(group);
            FFmpegSession *ffmpegSession = [FFmpegKit executeWithArgumentsAsync:@[ @"-y", @"-i", input, @"-vf", @"scale=32:32", @"-c:v", @"mjpeg", output ]
                withCompleteCallback:^(FFmpegSession *session) {
                    dispatch_group_leave(group);
                }
                withLogCallback:nil
                withStatisticsCallback:^(Statistics *s) {
                    [statisticsLock lock];
                    statistics[i]++;
                    [statisticsLock unlock];
                }];
            [ffmpegSessions addObject:ffmpegSession];

            dispatch_group_enter(group);
            [ffprobeSessions addObject:[FFprobeKit executeWithArgumentsAsync:@[ @"-v", @"error", @"-show_entries", @"format=format_name", @"-of", @"default=nw=1", input ]
                                                        withCompleteCallback:^(FFprobeSession *session) {
                                                            dispatch_group_leave(group);
                                                        }]];

            dispatch_group_enter(group);
            [mediaInformationSessions addObject:[FFprobeKit getMediaInformationAsync:input
                                                                 withCompleteCallback:^(MediaInformationSession *session) {
                                                                     dispatch_group_leave(group);
                                                                 }]];
        }

        if (dispatch_group_wait(group, dispatch_time(DISPATCH_TIME_NOW, 120 * NSEC_PER_SEC)) != 0) {
            printf("FAIL sessions did not complete within 120 s\n");
            return 1;
        }

        for (int i = 0; i < SessionsPerKind; i++) {
            FFmpegSession *ffmpegSession = ffmpegSessions[i];
            check([ReturnCode isSuccess:[ffmpegSession getReturnCode]], [NSString stringWithFormat:@"ffmpeg %d returned %@", i, [ffmpegSession getReturnCode]]);
            check([[ffmpegSession getAllLogs] count] > 0, [NSString stringWithFormat:@"ffmpeg %d has no logs", i]);
            [statisticsLock lock];
            int statisticsCount = statistics[i];
            [statisticsLock unlock];
            check(statisticsCount > 0, [NSString stringWithFormat:@"ffmpeg %d got no statistics callback", i]);

            FFprobeSession *ffprobeSession = ffprobeSessions[i];
            NSString *output = [ffprobeSession getOutput];
            check([ReturnCode isSuccess:[ffprobeSession getReturnCode]], [NSString stringWithFormat:@"ffprobe %d returned %@", i, [ffprobeSession getReturnCode]]);
            check([output containsString:@"format_name=mov"], [NSString stringWithFormat:@"ffprobe %d output is \"%@\"", i, output]);

            MediaInformationSession *mediaInformationSession = mediaInformationSessions[i];
            check([[[mediaInformationSession getMediaInformation] getFormat] containsString:@"mov"], [NSString stringWithFormat:@"media information %d is missing", i]);
        }

        printf("%s: %d sessions of each kind, %d failures\n", failures == 0 ? "PASS" : "FAIL", SessionsPerKind, failures);
        return failures == 0 ? 0 : 1;
    }
}
