/* App-owned metadata helper. Never loads or changes guest executables. */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static uid_t owner;
static gid_t group;

static long mount_id(int fd) {
    char path[64], line[256];
    snprintf(path, sizeof(path), "/proc/self/fdinfo/%d", fd);
    FILE *info = fopen(path, "re");
    if (!info) return -1;
    long id = -1;
    while (fgets(line, sizeof(line), info)) {
        if (sscanf(line, "mnt_id: %ld", &id) == 1) break;
    }
    fclose(info);
    return id;
}

static int visit(int fd, long mount, unsigned depth) {
    struct stat st;
    if (depth > 256 || fstat(fd, &st) || mount_id(fd) != mount) return -1;
    /* A hardlink can alias an inode outside the managed tree. Fail closed. */
    if (!S_ISDIR(st.st_mode) && st.st_nlink > 1) return -1;
    if (S_ISDIR(st.st_mode)) {
        int readable = openat(fd, ".", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
        if (readable < 0) return -1;
        DIR *dir = fdopendir(readable);
        if (!dir) { close(readable); return -1; }
        int failed = 0;
        struct dirent *entry;
        errno = 0;
        while ((entry = readdir(dir))) {
            if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, "..")) continue;
            int child = openat(fd, entry->d_name, O_PATH | O_NOFOLLOW | O_CLOEXEC);
            if (child < 0) { failed = 1; break; }
            int result = visit(child, mount, depth + 1);
            close(child);
            if (result) { failed = 1; break; }
            errno = 0;
        }
        if (errno) failed = 1;
        closedir(dir);
        if (failed) return -1;
    }
    /* Empty-path chown acts on the pinned inode, including symlinks. */
    return fchownat(fd, "", owner, group, AT_EMPTY_PATH | AT_SYMLINK_NOFOLLOW);
}

static int open_root(const char *path) {
    if (*path != '/' || strlen(path) >= PATH_MAX) return -1;
    char copy[PATH_MAX];
    strcpy(copy, path + 1);
    int fd = open("/", O_PATH | O_DIRECTORY | O_CLOEXEC);
    char *next = NULL;
    for (char *part = strtok_r(copy, "/", &next); part; part = strtok_r(NULL, "/", &next)) {
        if (!strcmp(part, ".") || !strcmp(part, "..")) { close(fd); return -1; }
        int child = openat(fd, part, O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        close(fd);
        if (child < 0) return -1;
        fd = child;
    }
    return fd;
}

int main(int argc, char **argv) {
    if (argc < 4) return 2;
    char *end;
    unsigned long uid = strtoul(argv[1], &end, 10);
    if (!*argv[1] || *end || uid > INT_MAX) return 2;
    unsigned long gid = strtoul(argv[2], &end, 10);
    if (!*argv[2] || *end || gid > INT_MAX) return 2;
    owner = (uid_t)uid; group = (gid_t)gid;
    for (int i = 3; i < argc; i++) {
        int fd = open_root(argv[i]);
        if (fd < 0) return 1;
        long mount = mount_id(fd);
        int result = mount < 0 ? -1 : visit(fd, mount, 0);
        close(fd);
        if (result) { fputs("Managed ownership synchronization failed\n", stderr); return 1; }
    }
    return 0;
}
