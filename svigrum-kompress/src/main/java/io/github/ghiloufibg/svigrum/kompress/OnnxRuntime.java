package io.github.ghiloufibg.svigrum.kompress;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

/**
 * Calls the ONNX Runtime C API. Its functions sit in one table whose order is frozen: the numbers
 * below are positions in {@code struct OrtApi} of onnxruntime_c_api.h.
 */
public final class OnnxRuntime {
  private static final int API_VERSION = 17;
  private static final int LOG_WARNINGS = 2;
  private static final int MAX_TEXT = 1 << 20;

  private static final int GET_ERROR_MESSAGE = 2;
  private static final int CREATE_ENV = 3;
  private static final int DISABLE_TELEMETRY = 6;
  private static final int CREATE_SESSION_FROM_ARRAY = 8;
  static final int RUN = 9;
  private static final int CREATE_SESSION_OPTIONS = 10;
  private static final int DISABLE_MEMORY_PATTERN = 17;
  private static final int DISABLE_CPU_ARENA = 19;
  private static final int SET_INTRA_OP_THREADS = 24;
  static final int CREATE_TENSOR = 49;
  static final int GET_TENSOR_DATA = 51;
  static final int GET_DIMENSIONS_COUNT = 61;
  static final int GET_DIMENSIONS = 62;
  static final int GET_TENSOR_SHAPE = 65;
  private static final int CREATE_CPU_MEMORY_INFO = 69;
  private static final int RELEASE_STATUS = 93;
  static final int RELEASE_SESSION = 95;
  static final int RELEASE_VALUE = 96;
  static final int RELEASE_TENSOR_SHAPE = 99;
  private static final int RELEASE_SESSION_OPTIONS = 100;
  private static final int ADD_SESSION_CONFIG_ENTRY = 130;

  private static final Linker LINKER = Linker.nativeLinker();
  private static final MethodHandle GET_API_BASE = handle(FunctionDescriptor.of(ADDRESS));
  private static final MethodHandle GET_API = handle(FunctionDescriptor.of(ADDRESS, JAVA_INT));
  private static final MethodHandle RELEASE = handle(FunctionDescriptor.ofVoid(ADDRESS));
  private static final MethodHandle MESSAGE = handle(FunctionDescriptor.of(ADDRESS, ADDRESS));
  private static final MethodHandle POINTER = handle(status(ADDRESS));
  private static final MethodHandle POINTER_INT = handle(status(ADDRESS, JAVA_INT));
  static final MethodHandle POINTER_POINTER = handle(status(ADDRESS, ADDRESS));
  private static final MethodHandle POINTER_POINTER_POINTER =
      handle(status(ADDRESS, ADDRESS, ADDRESS));
  static final MethodHandle POINTER_POINTER_SIZE = handle(status(ADDRESS, ADDRESS, JAVA_LONG));
  private static final MethodHandle INT_INT_POINTER = handle(status(JAVA_INT, JAVA_INT, ADDRESS));
  private static final MethodHandle INT_POINTER_POINTER =
      handle(status(JAVA_INT, ADDRESS, ADDRESS));
  private static final MethodHandle NEW_SESSION =
      handle(status(ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS));
  static final MethodHandle NEW_TENSOR =
      handle(status(ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, JAVA_INT, ADDRESS));
  static final MethodHandle RUN_SESSION =
      handle(status(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS));

  private final MemorySegment functions;
  private final MemorySegment environment;
  private final MemorySegment memory;

  private OnnxRuntime(final Path library) {
    try {
      final MemorySegment base =
          (MemorySegment)
              GET_API_BASE.invokeExact(
                  SymbolLookup.libraryLookup(library, Arena.global())
                      .find("OrtGetApiBase")
                      .orElseThrow(
                          () -> new SvigrumCompressionException(library + " is not ONNX Runtime")));
      final MemorySegment getApi = base.reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0);
      this.functions = (MemorySegment) GET_API.invokeExact(getApi, API_VERSION);
    } catch (final SvigrumCompressionException e) {
      throw e;
    } catch (final Throwable e) {
      throw new SvigrumCompressionException("Cannot load ONNX Runtime from " + library, e);
    }
    if (functions.equals(MemorySegment.NULL)) {
      throw new SvigrumCompressionException("ONNX Runtime is too old: " + library);
    }
    this.environment =
        create(
            out ->
                (MemorySegment)
                    INT_POINTER_POINTER.invokeExact(
                        function(CREATE_ENV),
                        LOG_WARNINGS,
                        Arena.global().allocateFrom("svigrum"),
                        out));
    call(() -> (MemorySegment) POINTER.invokeExact(function(DISABLE_TELEMETRY), environment));
    this.memory =
        create(
            out ->
                (MemorySegment)
                    INT_INT_POINTER.invokeExact(function(CREATE_CPU_MEMORY_INFO), 0, 0, out));
  }

  /** Loads the shared library. The library stays loaded until the process ends. */
  public static OnnxRuntime load(final Path library) {
    return new OnnxRuntime(library);
  }

  /**
   * Loads a model. The file is mapped, so that it never fills the heap.
   *
   * @param threads how many threads calculate, or 0 for one per processor core
   */
  public OnnxSession open(final Path model, final int threads) {
    final MemorySegment options =
        create(out -> (MemorySegment) POINTER.invokeExact(function(CREATE_SESSION_OPTIONS), out));
    try (Arena arena = Arena.ofConfined();
        FileChannel file = FileChannel.open(model)) {
      call(
          () ->
              (MemorySegment)
                  POINTER_INT.invokeExact(function(SET_INTRA_OP_THREADS), options, threads));
      saveMemory(options);
      // Idle threads would otherwise keep the processor busy between two requests.
      call(
          () ->
              (MemorySegment)
                  POINTER_POINTER_POINTER.invokeExact(
                      function(ADD_SESSION_CONFIG_ENTRY),
                      options,
                      arena.allocateFrom("session.intra_op.allow_spinning"),
                      arena.allocateFrom("0")));
      final MemorySegment bytes = file.map(FileChannel.MapMode.READ_ONLY, 0, file.size(), arena);
      return new OnnxSession(
          this,
          create(
              out ->
                  (MemorySegment)
                      NEW_SESSION.invokeExact(
                          function(CREATE_SESSION_FROM_ARRAY),
                          environment,
                          bytes,
                          bytes.byteSize(),
                          options,
                          out)));
    } catch (final IOException e) {
      throw new SvigrumCompressionException("Cannot read " + model + ": " + e, e);
    } finally {
      release(RELEASE_SESSION_OPTIONS, options);
    }
  }

  /** On Windows, inference without the arena is far too slow. */
  private void saveMemory(final MemorySegment options) {
    if (!System.getProperty("os.name").startsWith("Windows")) {
      call(() -> (MemorySegment) POINTER.invokeExact(function(DISABLE_MEMORY_PATTERN), options));
      call(() -> (MemorySegment) POINTER.invokeExact(function(DISABLE_CPU_ARENA), options));
    }
  }

  MemorySegment memory() {
    return memory;
  }

  MemorySegment function(final int position) {
    final long size = ADDRESS.byteSize();
    return functions.reinterpret((position + 1) * size).get(ADDRESS, position * size);
  }

  @FunctionalInterface
  interface Call {
    MemorySegment run() throws Throwable;
  }

  @FunctionalInterface
  interface Creation {
    MemorySegment run(MemorySegment out) throws Throwable;
  }

  /** Runs a call that writes one pointer, and returns that pointer. */
  MemorySegment create(final Creation creation) {
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment out = arena.allocate(ADDRESS);
      call(() -> creation.run(out));
      return out.get(ADDRESS, 0);
    }
  }

  void call(final Call call) {
    try {
      final MemorySegment status = call.run();
      if (!status.equals(MemorySegment.NULL)) {
        final MemorySegment text =
            (MemorySegment) MESSAGE.invokeExact(function(GET_ERROR_MESSAGE), status);
        final String message = text.reinterpret(MAX_TEXT).getString(0);
        release(RELEASE_STATUS, status);
        throw new SvigrumCompressionException("ONNX Runtime: " + message);
      }
    } catch (final SvigrumCompressionException e) {
      throw e;
    } catch (final Throwable e) {
      throw new SvigrumCompressionException("ONNX Runtime call failed", e);
    }
  }

  void release(final int position, final MemorySegment object) {
    try {
      RELEASE.invokeExact(function(position), object);
    } catch (final Throwable e) {
      throw new SvigrumCompressionException("ONNX Runtime release failed", e);
    }
  }

  private static FunctionDescriptor status(final MemoryLayout... arguments) {
    return FunctionDescriptor.of(ADDRESS, arguments);
  }

  private static MethodHandle handle(final FunctionDescriptor descriptor) {
    return LINKER.downcallHandle(descriptor);
  }

  static float[] floats(final MemorySegment data, final int count) {
    return data.reinterpret(count * JAVA_FLOAT.byteSize()).toArray(JAVA_FLOAT);
  }
}
