// AgentIDE — native PTY implementation (Phase 6).
//
// Real pseudo-terminal via /dev/ptmx + fork, NOT Runtime.exec().
// The shell gets a controlling terminal, job control and correct
// signal delivery, exactly like a local terminal emulator.
//
// JNI surface (com.agentide.terminal.pty.PtyNative, @JvmStatic):
//   startSession(shell, args, workingDirectory, environment, cols, rows) -> pid or -errno
//   readOutput(pid, buffer, maxBytes)  -> bytes read, 0 on EOF, -errno
//   writeInput(pid, data, length)      -> bytes written, -errno
//   resize(pid, cols, rows)            -> 0 or -errno
//   sendSignalToGroup(pid, signal)     -> 0 or -errno
//   pollExit(pid)                      -> exit code, or -1 while running
//   closeSession(pid)                  -> kills the process group, closes the fd, reaps
//
// NDK 28.2.13676358, bionic, arm64-v8a. No libutil dependency: the
// PTY is allocated with open("/dev/ptmx") + grantpt/unlockpt/ptsname,
// all in libc. Linked with -z max-page-size=16384 (16 KB pages).

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace {

struct Session {
    int masterFd = -1;
    // -1 while running; otherwise the exit code (or 128 + signal).
    int exitCode = -1;
    bool reaped = false;
};

std::map<int, Session> g_sessions;
std::mutex g_mutex;

std::string JniString(JNIEnv* env, jstring value) {
    if (value == nullptr) return std::string();
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return std::string();
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

std::vector<std::string> JniStringArray(JNIEnv* env, jobjectArray values) {
    std::vector<std::string> out;
    if (values == nullptr) return out;
    const jsize count = env->GetArrayLength(values);
    for (jsize i = 0; i < count; ++i) {
        auto element = static_cast<jstring>(env->GetObjectArrayElement(values, i));
        out.push_back(JniString(env, element));
        env->DeleteLocalRef(element);
    }
    return out;
}

bool HasEnv(const std::vector<std::string>& env, const char* key) {
    const size_t keyLen = strlen(key);
    for (const auto& entry : env) {
        if (entry.size() > keyLen && entry.compare(0, keyLen, key) == 0 && entry[keyLen] == '=') {
            return true;
        }
    }
    return false;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_agentide_terminal_pty_PtyNative_startSession(
    JNIEnv* env, jclass /* clazz */, jstring shell, jobjectArray args,
    jstring workingDirectory, jobjectArray environment, jint cols, jint rows) {
    // Convert every JNI string BEFORE fork: the child must never call JNI.
    const std::string shellPath = JniString(env, shell);
    const std::vector<std::string> argList = JniStringArray(env, args);
    const std::string workDir = JniString(env, workingDirectory);
    std::vector<std::string> envList = JniStringArray(env, environment);
    if (shellPath.empty()) return -EINVAL;
    if (!HasEnv(envList, "TERM")) envList.emplace_back("TERM=xterm-256color");

    const int masterFd = open("/dev/ptmx", O_RDWR | O_NOCTTY);
    if (masterFd < 0) return -errno;
    if (grantpt(masterFd) != 0 || unlockpt(masterFd) != 0) {
        const int saved = errno;
        close(masterFd);
        return -saved;
    }
    char slaveName[128];
    if (ptsname_r(masterFd, slaveName, sizeof(slaveName)) != 0) {
        const int saved = errno;
        close(masterFd);
        return -saved;
    }
    winsize ws{};
    ws.ws_col = static_cast<unsigned short>(cols > 0 ? cols : 80);
    ws.ws_row = static_cast<unsigned short>(rows > 0 ? rows : 24);
    ioctl(masterFd, TIOCSWINSZ, &ws);

    const pid_t pid = fork();
    if (pid < 0) {
        const int saved = errno;
        close(masterFd);
        return -saved;
    }
    if (pid == 0) {
        // Child: new session, controlling terminal, stdio on the slave.
        close(masterFd);
        if (setsid() < 0) _exit(127);
        const int slaveFd = open(slaveName, O_RDWR);
        if (slaveFd < 0) _exit(127);
        if (ioctl(slaveFd, TIOCSCTTY, 0) < 0) _exit(127);
        if (slaveFd != 0) dup2(slaveFd, 0);
        if (slaveFd != 1) dup2(slaveFd, 1);
        if (slaveFd != 2) dup2(slaveFd, 2);
        if (slaveFd > 2) close(slaveFd);
        if (!workDir.empty() && chdir(workDir.c_str()) != 0) {
            const char* msg = "agentide-pty: cannot chdir to working directory\r\n";
            (void)write(2, msg, strlen(msg));
            _exit(127);
        }
        // argv[0] = shell, then the caller's args; envp = caller's env.
        std::vector<char*> argv;
        argv.push_back(const_cast<char*>(shellPath.c_str()));
        for (const auto& arg : argList) argv.push_back(const_cast<char*>(arg.c_str()));
        argv.push_back(nullptr);
        std::vector<char*> envp;
        for (const auto& entry : envList) envp.push_back(const_cast<char*>(entry.c_str()));
        envp.push_back(nullptr);
        execve(shellPath.c_str(), argv.data(), envp.data());
        const char* msg = "agentide-pty: cannot exec shell\r\n";
        (void)write(2, msg, strlen(msg));
        _exit(127);
    }

    // Parent: keep the master fd, remember the session.
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        Session session;
        session.masterFd = masterFd;
        g_sessions[static_cast<int>(pid)] = session;
    }
    return static_cast<jint>(pid);
}

JNIEXPORT jint JNICALL
Java_com_agentide_terminal_pty_PtyNative_readOutput(
    JNIEnv* env, jclass /* clazz */, jint pid, jbyteArray buffer, jint maxBytes) {
    int masterFd = -1;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_sessions.find(static_cast<int>(pid));
        if (it == g_sessions.end()) return -EBADF;
        masterFd = it->second.masterFd;
    }
    std::vector<jbyte> chunk(static_cast<size_t>(maxBytes));
    ssize_t n;
    do {
        n = read(masterFd, chunk.data(), chunk.size());
    } while (n < 0 && errno == EINTR);
    if (n < 0) {
        // EIO means the slave side is closed (child exited): report EOF.
        if (errno == EIO) return 0;
        return -errno;
    }
    if (n == 0) return 0;
    env->SetByteArrayRegion(buffer, 0, static_cast<jsize>(n), chunk.data());
    return static_cast<jint>(n);
}

JNIEXPORT jint JNICALL
Java_com_agentide_terminal_pty_PtyNative_writeInput(
    JNIEnv* env, jclass /* clazz */, jint pid, jbyteArray data, jint length) {
    int masterFd = -1;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_sessions.find(static_cast<int>(pid));
        if (it == g_sessions.end()) return -EBADF;
        masterFd = it->second.masterFd;
    }
    std::vector<jbyte> bytes(static_cast<size_t>(length));
    env->GetByteArrayRegion(data, 0, length, bytes.data());
    ssize_t written = 0;
    while (written < length) {
        ssize_t n = write(masterFd, bytes.data() + written,
                          static_cast<size_t>(length - written));
        if (n < 0) {
            if (errno == EINTR) continue;
            return -errno;
        }
        written += n;
    }
    return static_cast<jint>(written);
}

JNIEXPORT jint JNICALL
Java_com_agentide_terminal_pty_PtyNative_resize(
    JNIEnv* /* env */, jclass /* clazz */, jint pid, jint cols, jint rows) {
    int masterFd = -1;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_sessions.find(static_cast<int>(pid));
        if (it == g_sessions.end()) return -EBADF;
        masterFd = it->second.masterFd;
    }
    winsize ws{};
    ws.ws_col = static_cast<unsigned short>(cols > 0 ? cols : 80);
    ws.ws_row = static_cast<unsigned short>(rows > 0 ? rows : 24);
    if (ioctl(masterFd, TIOCSWINSZ, &ws) != 0) return -errno;
    const pid_t pgid = getpgid(static_cast<pid_t>(pid));
    if (pgid > 0) kill(-pgid, SIGWINCH);
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_agentide_terminal_pty_PtyNative_sendSignalToGroup(
    JNIEnv* /* env */, jclass /* clazz */, jint pid, jint signal) {
    const pid_t pgid = getpgid(static_cast<pid_t>(pid));
    if (pgid <= 0) return -errno;
    if (kill(-pgid, static_cast<int>(signal)) != 0) return -errno;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_agentide_terminal_pty_PtyNative_pollExit(
    JNIEnv* /* env */, jclass /* clazz */, jint pid) {
    int status = 0;
    const pid_t result = waitpid(static_cast<pid_t>(pid), &status, WNOHANG);
    if (result == 0) return -1;  // Still running.
    if (result < 0) {
        if (errno == ECHILD) {
            std::lock_guard<std::mutex> lock(g_mutex);
            auto it = g_sessions.find(static_cast<int>(pid));
            if (it != g_sessions.end() && it->second.exitCode >= 0) return it->second.exitCode;
        }
        return -1;
    }
    int exitCode = 0;
    if (WIFEXITED(status)) {
        exitCode = WEXITSTATUS(status);
    } else if (WIFSIGNALED(status)) {
        exitCode = 128 + WTERMSIG(status);
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    auto it = g_sessions.find(static_cast<int>(pid));
    if (it != g_sessions.end()) {
        it->second.exitCode = exitCode;
        it->second.reaped = true;
    }
    return exitCode;
}

JNIEXPORT void JNICALL
Java_com_agentide_terminal_pty_PtyNative_closeSession(
    JNIEnv* /* env */, jclass /* clazz */, jint pid) {
    int masterFd = -1;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_sessions.find(static_cast<int>(pid));
        if (it == g_sessions.end()) return;
        masterFd = it->second.masterFd;
    }
    const pid_t pgid = getpgid(static_cast<pid_t>(pid));
    if (pgid > 0) kill(-pgid, SIGKILL);
    kill(static_cast<pid_t>(pid), SIGKILL);
    // Reap (bounded wait: SIGKILL cannot be ignored, so this is quick).
    for (int i = 0; i < 50; ++i) {
        int status = 0;
        const pid_t result = waitpid(static_cast<pid_t>(pid), &status, WNOHANG);
        if (result != 0) break;
        usleep(20 * 1000);
    }
    if (masterFd >= 0) close(masterFd);
    std::lock_guard<std::mutex> lock(g_mutex);
    g_sessions.erase(static_cast<int>(pid));
}

}  // extern "C"
