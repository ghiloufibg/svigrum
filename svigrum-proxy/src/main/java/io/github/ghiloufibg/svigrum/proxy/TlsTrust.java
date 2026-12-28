package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Trusts the built-in certificates, the operating system's certificates and an optional PEM bundle.
 * A certificate accepted by any of them is trusted.
 */
public final class TlsTrust {
  private static final System.Logger LOG = System.getLogger(TlsTrust.class.getName());
  private static final Path LINUX_BUNDLE = Path.of("/etc/ssl/certs/ca-certificates.crt");

  private TlsTrust() {}

  public static SSLContext context(final Settings settings) {
    try {
      final SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, new TrustManager[] {trustManager(settings)}, null);
      return context;
    } catch (final GeneralSecurityException e) {
      throw new SvigrumConfigException("Cannot set up TLS: " + e.getMessage(), e);
    }
  }

  public static boolean isStrict(final Settings settings) {
    return settings
        .get("TLS_STRICT")
        .map(value -> !List.of("0", "false", "no", "off").contains(value.strip().toLowerCase()))
        .orElse(true);
  }

  /** Whether the operating system's certificates can be read. */
  public static boolean hasSystemCertificates() {
    return systemStore().isPresent();
  }

  private static TrustManager trustManager(final Settings settings)
      throws GeneralSecurityException {
    if (!isStrict(settings)) {
      LOG.log(
          System.Logger.Level.WARNING,
          "TLS VERIFICATION IS DISABLED (TLS_STRICT=0): anyone on the network can read this"
              + " traffic, credentials included");
      return new UnverifiedTrust();
    }
    final List<Supplier<Optional<X509ExtendedTrustManager>>> trusted = new ArrayList<>();
    final Optional<X509ExtendedTrustManager> builtIn = Optional.of(managerFor(null));
    trusted.add(() -> builtIn);
    final Optional<String> bundle = settings.get("CA_BUNDLE");
    if (bundle.isPresent()) {
      final Optional<X509ExtendedTrustManager> own =
          Optional.of(managerFor(readBundle(Path.of(bundle.get()))));
      trusted.add(() -> own);
    }
    trusted.add(new SystemTrust());
    return new AnyOfTrust(List.copyOf(trusted));
  }

  /**
   * The operating system's certificates. Reading them takes most of the start-up time, so this
   * waits until a server is not trusted without them.
   */
  private static final class SystemTrust implements Supplier<Optional<X509ExtendedTrustManager>> {
    private Optional<X509ExtendedTrustManager> manager;

    @Override
    public synchronized Optional<X509ExtendedTrustManager> get() {
      if (manager == null) {
        manager = systemStore().flatMap(SystemTrust::managerOrNone);
      }
      return manager;
    }

    private static Optional<X509ExtendedTrustManager> managerOrNone(final KeyStore store) {
      try {
        return Optional.of(managerFor(store));
      } catch (final GeneralSecurityException e) {
        LOG.log(System.Logger.Level.DEBUG, "Operating system certificates are unusable", e);
        return Optional.empty();
      }
    }
  }

  private static Optional<KeyStore> systemStore() {
    final String system = System.getProperty("os.name", "").toLowerCase();
    try {
      if (system.contains("win")) {
        return Optional.of(loadStore("Windows-ROOT"));
      }
      if (system.contains("mac")) {
        return Optional.of(loadStore("KeychainStore-ROOT"));
      }
      return Files.isReadable(LINUX_BUNDLE)
          ? Optional.of(readBundle(LINUX_BUNDLE))
          : Optional.empty();
    } catch (final GeneralSecurityException
        | IOException
        | SvigrumConfigException
        | UnsatisfiedLinkError e) {
      // Native executables on macOS lack the Keychain's native code.
      LOG.log(System.Logger.Level.DEBUG, "Operating system certificates are unavailable", e);
      return Optional.empty();
    }
  }

  private static KeyStore loadStore(final String type)
      throws GeneralSecurityException, IOException {
    final KeyStore store = KeyStore.getInstance(type);
    store.load(null, null);
    return store;
  }

  static KeyStore readBundle(final Path path) {
    try (InputStream input = Files.newInputStream(path)) {
      final Collection<? extends Certificate> certificates =
          CertificateFactory.getInstance("X.509").generateCertificates(input);
      if (certificates.isEmpty()) {
        throw new SvigrumConfigException("No certificate found in " + path);
      }
      final KeyStore store = loadStore(KeyStore.getDefaultType());
      int index = 0;
      for (final Certificate certificate : certificates) {
        store.setCertificateEntry("bundle-" + index++, certificate);
      }
      return store;
    } catch (final IOException | GeneralSecurityException e) {
      throw new SvigrumConfigException("Cannot read the CA bundle " + path + ": " + e, e);
    }
  }

  private static X509ExtendedTrustManager managerFor(final KeyStore store)
      throws GeneralSecurityException {
    final TrustManagerFactory factory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init(store);
    for (final TrustManager manager : factory.getTrustManagers()) {
      if (manager instanceof final X509ExtendedTrustManager x509) {
        return x509;
      }
    }
    throw new GeneralSecurityException("No X.509 trust manager available");
  }

  @FunctionalInterface
  private interface Check {
    void on(X509ExtendedTrustManager manager) throws CertificateException;
  }

  private static final class AnyOfTrust extends X509ExtendedTrustManager {
    private final List<Supplier<Optional<X509ExtendedTrustManager>>> managers;

    private AnyOfTrust(final List<Supplier<Optional<X509ExtendedTrustManager>>> managers) {
      this.managers = managers;
    }

    private void any(final Check check) throws CertificateException {
      CertificateException failure = new CertificateException("No trusted certificates");
      for (final Supplier<Optional<X509ExtendedTrustManager>> source : managers) {
        final Optional<X509ExtendedTrustManager> manager = source.get();
        if (manager.isEmpty()) {
          continue;
        }
        try {
          check.on(manager.get());
          return;
        } catch (final CertificateException e) {
          failure = e;
        }
      }
      throw failure;
    }

    @Override
    public void checkClientTrusted(
        final X509Certificate[] chain, final String type, final Socket socket)
        throws CertificateException {
      any(manager -> manager.checkClientTrusted(chain, type, socket));
    }

    @Override
    public void checkServerTrusted(
        final X509Certificate[] chain, final String type, final Socket socket)
        throws CertificateException {
      any(manager -> manager.checkServerTrusted(chain, type, socket));
    }

    @Override
    public void checkClientTrusted(
        final X509Certificate[] chain, final String type, final SSLEngine engine)
        throws CertificateException {
      any(manager -> manager.checkClientTrusted(chain, type, engine));
    }

    @Override
    public void checkServerTrusted(
        final X509Certificate[] chain, final String type, final SSLEngine engine)
        throws CertificateException {
      any(manager -> manager.checkServerTrusted(chain, type, engine));
    }

    @Override
    public void checkClientTrusted(final X509Certificate[] chain, final String type)
        throws CertificateException {
      any(manager -> manager.checkClientTrusted(chain, type));
    }

    @Override
    public void checkServerTrusted(final X509Certificate[] chain, final String type)
        throws CertificateException {
      any(manager -> manager.checkServerTrusted(chain, type));
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return managers.stream()
          .flatMap(source -> source.get().stream())
          .flatMap(manager -> List.of(manager.getAcceptedIssuers()).stream())
          .toArray(X509Certificate[]::new);
    }
  }

  private static final class UnverifiedTrust extends X509ExtendedTrustManager {
    @Override
    public void checkClientTrusted(
        final X509Certificate[] chain, final String type, final Socket socket) {}

    @Override
    public void checkServerTrusted(
        final X509Certificate[] chain, final String type, final Socket socket) {}

    @Override
    public void checkClientTrusted(
        final X509Certificate[] chain, final String type, final SSLEngine engine) {}

    @Override
    public void checkServerTrusted(
        final X509Certificate[] chain, final String type, final SSLEngine engine) {}

    @Override
    public void checkClientTrusted(final X509Certificate[] chain, final String type) {}

    @Override
    public void checkServerTrusted(final X509Certificate[] chain, final String type) {}

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return new X509Certificate[0];
    }
  }
}
