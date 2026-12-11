package ua.nika.playstream;

/** MP3 через бібліотеку LAME (libnikalame.so, її збирає GitHub) — та сама, що в Ніці Аудіо. */
final class Mp3 {
    private static Boolean ok;

    private Mp3() { }

    static synchronized boolean available() {
        if (ok == null) {
            try {
                System.loadLibrary("nikalame");
                ok = true;
            } catch (Throwable e) {
                ok = false;
            }
        }
        return ok;
    }

    static native long init(int rate, int channels, int kbps);

    /** pcm — 16 біт, для стерео по черзі лівий і правий; n — відліків на один канал. */
    static native int encode(long h, int channels, short[] pcm, int n, byte[] out);

    static native int flush(long h, byte[] out);

    static native void close(long h);
}
