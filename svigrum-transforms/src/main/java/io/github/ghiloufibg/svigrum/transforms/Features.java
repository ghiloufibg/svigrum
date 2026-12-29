package io.github.ghiloufibg.svigrum.transforms;

/**
 * What the compressor may do besides compressing.
 *
 * @param staleReads replaces reads of files that were changed later
 * @param unusedReads replaces reads of files that were not used for a while
 * @param expansions adds originals that the user's question seems to need, in token mode
 */
public record Features(boolean staleReads, boolean unusedReads, boolean expansions) {
  public static final Features DEFAULT = new Features(true, false, true);
}
