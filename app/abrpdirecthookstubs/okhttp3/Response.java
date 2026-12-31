package okhttp3;

public class Response {
    public int code() { return 0; }
    public boolean isSuccessful() { return false; }
    public String header(String name) { return null; }
    public ResponseBody body() { return null; }
    public Builder newBuilder() { return new Builder(); }

    public static class Builder {
        public Builder() {}
        public Builder request(Request request) { return this; }
        public Builder protocol(Protocol protocol) { return this; }
        public Builder code(int code) { return this; }
        public Builder message(String message) { return this; }
        public Builder header(String name, String value) { return this; }
        public Builder body(ResponseBody body) { return this; }
        public Response build() { return null; }
    }
}
