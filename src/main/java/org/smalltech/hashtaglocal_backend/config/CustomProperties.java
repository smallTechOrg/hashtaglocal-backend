package org.smalltech.hashtaglocal_backend.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

public class CustomProperties {

  @Configuration
  @ConfigurationProperties(prefix = "app")
  @Data
  public static class App {
    private Geo geo = new Geo();
    private Share share = new Share();

    @Data
    public static class Geo {
      private double verifyRadiusMeters;
    }

    /** Shared links: the preview pages served at /share/** for WhatsApp and other link previews. */
    @Data
    public static class Share {
      /**
       * Public address of this API as seen from outside (e.g. https://api.smalltech.in/local), used
       * in the preview's absolute links. Blank: taken from the incoming request, which works behind
       * the load balancer because the forwarded headers are honoured.
       */
      private String publicBaseUrl = "";

      /** The website people are sent on to when they open a shared link. */
      private String webBaseUrl = "https://local.smalltech.in";
    }
  }

  @Configuration
  @ConfigurationProperties(prefix = "google")
  @Data
  public static class Google {
    private Storage storage = new Storage();

    @Data
    public static class Storage {
      private String bucketName;
    }
  }
}
