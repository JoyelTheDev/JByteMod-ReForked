package dev.joyel.attach;

import java.util.List;
import java.util.regex.Pattern;

public record HttpTrace(boolean running, long dropped, List<Request> requests) {

    public record Request(long time, String thread, String client, String method, String url, String caller,
                          String headers) {
        private static final Pattern SECRET_HEADER = Pattern.compile(
                "(?im)^([^:\\n]*(?:authorization|cookie|token|api-?key|secret|password|session)[^:\\n]*): .*$");
        private static final Pattern USER_INFO = Pattern.compile("(?<=://)[^/?#]*@");
        private static final Pattern QUERY_VALUE = Pattern.compile("([?&][^=&#]*=)[^&#]*");

        public String maskedUrl() {
            String withoutUser = USER_INFO.matcher(url).replaceFirst("****@");
            return QUERY_VALUE.matcher(withoutUser).replaceAll("$1****");
        }

        public String maskedHeaders() {
            return SECRET_HEADER.matcher(headers).replaceAll("$1: ****");
        }
    }
}
