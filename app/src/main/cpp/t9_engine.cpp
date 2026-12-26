// Pulse Dialer - native T9 contact search engine.
//
// Keeps the per-contact T9 index in native memory and answers keypad queries
// in a single pass without touching the JVM heap. Contact names are mapped to
// digits (2=ABC ... 9=WXYZ) so a numeric keypad sequence matches names as well
// as phone numbers.

#include <jni.h>

#include <algorithm>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

namespace {

struct ContactIndex {
    std::string nameUpper;
    std::string nameT9;                 // digits with spaces between words
    std::string nameT9Compact;          // digits without spaces
    std::vector<std::string> words;     // per-word digit strings
    std::string numberDigits;
};

std::mutex g_mutex;
std::vector<ContactIndex> g_contacts;

inline char digitFor(char c) {
    if (c >= 'A' && c <= 'C') return '2';
    if (c >= 'D' && c <= 'F') return '3';
    if (c >= 'G' && c <= 'I') return '4';
    if (c >= 'J' && c <= 'L') return '5';
    if (c >= 'M' && c <= 'O') return '6';
    if (c >= 'P' && c <= 'S') return '7';
    if (c >= 'T' && c <= 'V') return '8';
    if (c >= 'W' && c <= 'Z') return '9';
    return 0;
}

std::string toUpperAscii(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (unsigned char c : s) {
        if (c >= 'a' && c <= 'z') {
            out.push_back(static_cast<char>(c - 'a' + 'A'));
        } else {
            out.push_back(static_cast<char>(c));
        }
    }
    return out;
}

std::string digitsOnly(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (unsigned char c : s) {
        if (c >= '0' && c <= '9') out.push_back(static_cast<char>(c));
    }
    return out;
}

ContactIndex buildIndex(const std::string& nameUtf8, const std::string& number) {
    ContactIndex c;
    c.numberDigits = digitsOnly(number);
    std::string upper = toUpperAscii(nameUtf8);
    c.nameUpper = upper;

    std::string t9;
    std::string compact;
    std::string curWord;
    bool lastWasSpace = true;
    t9.reserve(upper.size());
    compact.reserve(upper.size());

    for (unsigned char ch : upper) {
        char d = 0;
        if (ch >= 'A' && ch <= 'Z') {
            d = digitFor(static_cast<char>(ch));
        } else if (ch >= '0' && ch <= '9') {
            d = static_cast<char>(ch);
        }
        if (d) {
            t9.push_back(d);
            curWord.push_back(d);
            compact.push_back(d);
            lastWasSpace = false;
        } else {
            if (!curWord.empty()) {
                c.words.push_back(curWord);
                curWord.clear();
            }
            if (!lastWasSpace && !t9.empty()) {
                t9.push_back(' ');
                lastWasSpace = true;
            }
        }
    }
    if (!curWord.empty()) c.words.push_back(curWord);
    c.nameT9 = std::move(t9);
    c.nameT9Compact = std::move(compact);
    return c;
}

int scoreContact(const ContactIndex& c, const std::string& q) {
    int best = 0;

    // --- Phone number matching -------------------------------------------
    const std::string& num = c.numberDigits;
    if (!num.empty()) {
        // Subscriber number without the country code, ranked like a plain number.
        const bool hasCountryCode = num.size() > 10;
        const size_t local = hasCountryCode ? num.size() - 10 : 0;
        if (num == q) {
            best = std::max(best, 1200);
        } else if (num.size() >= q.size() && num.compare(0, q.size(), q) == 0) {
            int penalty = std::min<int>(200, static_cast<int>(num.size() - q.size()));
            best = std::max(best, 1000 - penalty);
        } else if (hasCountryCode && q.size() <= 10 && num.compare(local, q.size(), q) == 0) {
            best = std::max(best, q.size() == 10 ? 1190 : 1000 - static_cast<int>(10 - q.size()));
        } else if (num.find(q) != std::string::npos) {
            best = std::max(best, 600);
        }
    }

    // --- Name T9 matching ------------------------------------------------
    if (!c.nameT9Compact.empty()) {
        if (c.nameT9Compact == q) {
            best = std::max(best, 1150);
        } else if (c.nameT9Compact.size() >= q.size() &&
                   c.nameT9Compact.compare(0, q.size(), q) == 0) {
            int penalty = std::min<int>(150, static_cast<int>(c.nameT9Compact.size() - q.size()));
            best = std::max(best, 950 - penalty);
        }
        for (size_t i = 0; i < c.words.size(); ++i) {
            const std::string& w = c.words[i];
            if (w.size() >= q.size() && w.compare(0, q.size(), q) == 0) {
                int penalty = std::min<int>(120, static_cast<int>(w.size() - q.size()));
                int sc = (i == 0 ? 980 : 900) - penalty;
                best = std::max(best, sc);
            }
        }
        if (best < 500 && c.nameT9Compact.find(q) != std::string::npos) {
            best = std::max(best, 450);
        }
    }

    return best;
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_anas_pulsedialer_t9_T9Engine_nativeSetContacts(
        JNIEnv* env, jclass /*clazz*/, jobjectArray names, jobjectArray numbers) {
    if (names == nullptr || numbers == nullptr) return;
    jsize n = env->GetArrayLength(names);
    std::vector<ContactIndex> next;
    next.reserve(static_cast<size_t>(n));

    for (jsize i = 0; i < n; ++i) {
        jstring jn = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        jstring jnum = static_cast<jstring>(env->GetObjectArrayElement(numbers, i));
        const char* cn = jn ? env->GetStringUTFChars(jn, nullptr) : nullptr;
        const char* cnum = jnum ? env->GetStringUTFChars(jnum, nullptr) : nullptr;
        next.push_back(buildIndex(cn ? cn : "", cnum ? cnum : ""));
        if (cn) env->ReleaseStringUTFChars(jn, cn);
        if (cnum) env->ReleaseStringUTFChars(jnum, cnum);
        if (jn) env->DeleteLocalRef(jn);
        if (jnum) env->DeleteLocalRef(jnum);
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    g_contacts.swap(next);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_anas_pulsedialer_t9_T9Engine_nativeSearch(
        JNIEnv* env, jclass /*clazz*/, jstring jquery) {
    std::string q;
    if (jquery != nullptr) {
        const char* cq = env->GetStringUTFChars(jquery, nullptr);
        if (cq) {
            q = digitsOnly(toUpperAscii(cq));
            env->ReleaseStringUTFChars(jquery, cq);
        }
    }
    if (q.empty()) return env->NewIntArray(0);

    std::vector<std::pair<int, int>> scored;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        scored.reserve(g_contacts.size());
        for (int i = 0; i < static_cast<int>(g_contacts.size()); ++i) {
            int sc = scoreContact(g_contacts[static_cast<size_t>(i)], q);
            if (sc > 0) scored.emplace_back(sc, i);
        }
    }

    std::sort(scored.begin(), scored.end(), [](const auto& a, const auto& b) {
        if (a.first != b.first) return a.first > b.first;
        return a.second < b.second;
    });

    jintArray out = env->NewIntArray(static_cast<jsize>(scored.size()));
    if (out != nullptr && !scored.empty()) {
        std::vector<jint> ids;
        ids.reserve(scored.size());
        for (const auto& s : scored) ids.push_back(s.second);
        env->SetIntArrayRegion(out, 0, static_cast<jsize>(ids.size()), ids.data());
    }
    return out;
}
