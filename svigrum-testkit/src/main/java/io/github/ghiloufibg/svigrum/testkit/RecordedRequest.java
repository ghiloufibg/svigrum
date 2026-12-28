package io.github.ghiloufibg.svigrum.testkit;

import com.sun.net.httpserver.Headers;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;

public record RecordedRequest(
    String method, String path, String query, Headers headers, byte[] body) {
  public Json.Obj json() {
    return JsonReader.readObject(body);
  }
}
