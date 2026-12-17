
/* File protocol hooks for FFmpegKitWorker, see libavutil/file.h */

static file_open_function _file_open_function = NULL;
static file_check_function _file_check_function = NULL;

file_open_function av_get_file_open(void) {
    return _file_open_function;
}

file_check_function av_get_file_check(void) {
    return _file_check_function;
}

void av_set_file_open(file_open_function open_function) {
    _file_open_function = open_function;
}

void av_set_file_check(file_check_function check_function) {
    _file_check_function = check_function;
}
