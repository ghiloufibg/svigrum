package io.github.ghiloufibg.svigrum.kompress;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** One loaded model. Safe to use from several threads, as ONNX Runtime sessions are. */
public final class OnnxSession implements AutoCloseable {
  private static final int ELEMENT_INT32 = 6;
  private static final int ELEMENT_INT64 = 7;

  /** A model input with its shape. */
  public sealed interface Tensor {
    long[] shape();
  }

  @SuppressWarnings("ArrayRecordComponent")
  public record Ints(int[] values, long... shape) implements Tensor {}

  @SuppressWarnings("ArrayRecordComponent")
  public record Longs(long[] values, long... shape) implements Tensor {}

  private final OnnxRuntime runtime;
  private final MemorySegment session;

  OnnxSession(final OnnxRuntime runtime, final MemorySegment session) {
    this.runtime = runtime;
    this.session = session;
  }

  /** Runs the model and returns one of its float outputs, flattened. */
  public float[] run(final Map<String, Tensor> inputs, final String output) {
    final List<MemorySegment> created = new ArrayList<>();
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment names = arena.allocate(ADDRESS, inputs.size());
      final MemorySegment values = arena.allocate(ADDRESS, inputs.size());
      for (final Map.Entry<String, Tensor> input : inputs.entrySet()) {
        final int index = created.size();
        created.add(tensor(arena, input.getValue()));
        names.setAtIndex(ADDRESS, index, arena.allocateFrom(input.getKey()));
        values.setAtIndex(ADDRESS, index, created.get(index));
      }
      final MemorySegment outputs = arena.allocate(ADDRESS);
      outputs.set(ADDRESS, 0, arena.allocateFrom(output));
      final long inputCount = inputs.size();
      final MemorySegment result =
          runtime.create(
              out ->
                  (MemorySegment)
                      OnnxRuntime.RUN_SESSION.invokeExact(
                          runtime.function(OnnxRuntime.RUN),
                          session,
                          MemorySegment.NULL,
                          names,
                          values,
                          inputCount,
                          outputs,
                          1L,
                          out));
      created.add(result);
      final MemorySegment data =
          runtime.create(
              out ->
                  (MemorySegment)
                      OnnxRuntime.POINTER_POINTER.invokeExact(
                          runtime.function(OnnxRuntime.GET_TENSOR_DATA), result, out));
      return OnnxRuntime.floats(data, elements(arena, result));
    } finally {
      created.forEach(value -> runtime.release(OnnxRuntime.RELEASE_VALUE, value));
    }
  }

  private MemorySegment tensor(final Arena arena, final Tensor tensor) {
    final MemorySegment data =
        switch (tensor) {
          case final Ints ints -> arena.allocateFrom(JAVA_INT, ints.values());
          case final Longs longs -> arena.allocateFrom(JAVA_LONG, longs.values());
        };
    final int type = tensor instanceof Ints ? ELEMENT_INT32 : ELEMENT_INT64;
    final MemorySegment shape = arena.allocateFrom(JAVA_LONG, tensor.shape());
    final long rank = tensor.shape().length;
    final long bytes = data.byteSize();
    return runtime.create(
        out ->
            (MemorySegment)
                OnnxRuntime.NEW_TENSOR.invokeExact(
                    runtime.function(OnnxRuntime.CREATE_TENSOR),
                    runtime.memory(),
                    data,
                    bytes,
                    shape,
                    rank,
                    type,
                    out));
  }

  private int elements(final Arena arena, final MemorySegment value) {
    final MemorySegment info =
        runtime.create(
            out ->
                (MemorySegment)
                    OnnxRuntime.POINTER_POINTER.invokeExact(
                        runtime.function(OnnxRuntime.GET_TENSOR_SHAPE), value, out));
    try {
      final MemorySegment rank = arena.allocate(JAVA_LONG);
      runtime.call(
          () ->
              (MemorySegment)
                  OnnxRuntime.POINTER_POINTER.invokeExact(
                      runtime.function(OnnxRuntime.GET_DIMENSIONS_COUNT), info, rank));
      final long count = rank.get(JAVA_LONG, 0);
      final MemorySegment dimensions = arena.allocate(JAVA_LONG, Math.max(count, 1));
      runtime.call(
          () ->
              (MemorySegment)
                  OnnxRuntime.POINTER_POINTER_SIZE.invokeExact(
                      runtime.function(OnnxRuntime.GET_DIMENSIONS), info, dimensions, count));
      long product = 1;
      for (int i = 0; i < count; i++) {
        product *= dimensions.getAtIndex(JAVA_LONG, i);
      }
      return Math.toIntExact(product);
    } finally {
      runtime.release(OnnxRuntime.RELEASE_TENSOR_SHAPE, info);
    }
  }

  @Override
  public void close() {
    runtime.release(OnnxRuntime.RELEASE_SESSION, session);
  }
}
