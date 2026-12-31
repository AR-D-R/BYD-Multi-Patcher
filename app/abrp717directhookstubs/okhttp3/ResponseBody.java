package okhttp3;

import java.io.IOException;

import okio.BufferedSource;

public abstract class ResponseBody {
    public MediaType contentType() { return null; }
    public byte[] bytes() throws IOException { return new byte[0]; }
    public static ResponseBody create(MediaType contentType, long contentLength, BufferedSource source) { return null; }
}
