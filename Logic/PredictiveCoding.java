package Logic;

import javafx.application.Application;
import Visualization.Visualizer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * PredictiveCoding.java
 * DSAI 325 – Introduction to Information Theory
 * Assignment 5: 2-D Feed Backward Predictive Coding (DPCM)
 *
 * ─── Feed-Backward Architecture (from lecture PDF) ───────────────────────────
 *
 *  ENCODER (per pixel, raster order):
 *    1. Predict  u~(n)  from previously RECONSTRUCTED neighbours  [not originals]
 *    2. Error    e(n)   = u(n) - u~(n)
 *    3. Quantize e^(n)  = Q[ e(n) ]           -- store quantised index
 *    4. Reconstruct u^(n) = u~(n) + e^(n)     -- feed back into predictor context
 *
 *  DECODER (per pixel, same raster order):
 *    1. Predict  u~(n)  from previously RECONSTRUCTED neighbours  (identical context)
 *    2. De-quantize e^(n) from stored index
 *    3. Reconstruct u^(n) = u~(n) + e^(n)
 *
 *  Because both sides maintain the same reconstructed context the decoder needs
 *  no side information beyond the stream of quantisation indices + quantiser delta.
 *
 * ─── Quantiser Design ────────────────────────────────────────────────────────
 *
 *  Residuals for an 8-bit image lie in [-255, +255].
 *  A symmetric mid-rise uniform quantiser with L levels and step size
 *
 *      delta = 512 / L          (covers the full [-256, +256) range symmetrically)
 *
 *  maps a residual e to index   k = floor((e + 256) / delta)   clipped to [0, L-1]
 *  and reconstructs via centroid  e^ = (k + 0.5) * delta - 256
 *
 *  This is a FIXED, a-priori quantiser -- no side-information about the residual
 *  distribution is needed, which is exactly what makes Feed-Backward practical.
 *
 * ─── Compression Ratio ───────────────────────────────────────────────────────
 *
 *  Original:  8 bits/pixel  (grayscale)
 *  Encoded:   ceil(log2(L)) bits/pixel  (quantisation index)
 *  Ratio:     8 / ceil(log2(L))
 *
 *  e.g.  L=8   -> 3 bpp  -> ratio 8/3 = 2.67
 *        L=16  -> 4 bpp  -> ratio 8/4 = 2.00
 *        L=32  -> 5 bpp  -> ratio 8/5 = 1.60
 *        L=4   -> 2 bpp  -> ratio 8/2 = 4.00
 *        L=64  -> 6 bpp  -> ratio 8/6 = 1.33
 */
public class PredictiveCoding {

    // =========================================================================
    // Predictor Types
    // =========================================================================

    public enum PredictorType {
        ORDER_1  ("Order-1"),
        ORDER_2  ("Order-2"),
        ADAPTIVE ("Adaptive MED");

        public final String displayName;
        PredictorType(String d) { this.displayName = d; }

        @Override public String toString() { return displayName; }
    }

    // =========================================================================
    // Result Record
    // =========================================================================

    public static class CompressionResult {
        // Images
        public int[][] originalGray;    // [H][W] grayscale pixel values
        public int[][] reconstructed;   // [H][W] reconstructed pixel values

        // Metadata
        public int    imageWidth;
        public int    imageHeight;
        public String sourceFileName;

        // Parameters
        public PredictorType predictorType;
        public int           quantizationLevels;

        // Stored bitstream (quantisation indices)
        public int[][] quantizedIndices;    // [H][W]  values in [0, L-1]

        // Quantiser parameters (fixed, derived from L only -- no per-image side info)
        public double quantizerStep;        // delta = 512 / L
        public int    bitsPerIndex;         // ceil(log2(L))

        // Size (bits)
        public long originalSizeBits;
        public long encodedSizeBits;

        // Metrics
        public double mse;
        public double compressionRatio;

        // Timing (nanoseconds) -- only the two critical algorithm functions
        public long encodingTimeNs;     // encode(): predict + residual + quantise + reconstruct
        public long decodingTimeNs;     // decode(): predict + dequantise + reconstruct

        // Explanation output path
        public String explanationFilePath;
    }

    // =========================================================================
    // Main Entry Point
    // =========================================================================

    public static void main(String[] args) {
        Application.launch(Visualizer.class, args);
    }

    // =========================================================================
    // Public API  (called by Visualizer)
    // =========================================================================

    /**
     * Runs the complete DPCM pipeline and returns a fully-populated CompressionResult.
     *
     * @param rgbImage        Source image (any colour type; converted to grayscale first)
     * @param predictorType   Which predictor formula to use
     * @param quantLevels     Number of uniform quantisation levels (e.g. 4, 8, 16, 32)
     * @param sourceFileName  Original filename (for labelling output files)
     * @param explanationsDir Directory where the explanation .txt file is written
     */
    public static CompressionResult compress(
            BufferedImage rgbImage,
            PredictorType predictorType,
            int           quantLevels,
            String        sourceFileName,
            String        explanationsDir) {

        CompressionResult r   = new CompressionResult();
        r.predictorType       = predictorType;
        r.quantizationLevels  = quantLevels;
        r.sourceFileName      = sourceFileName;
        r.imageWidth          = rgbImage.getWidth();
        r.imageHeight         = rgbImage.getHeight();

        int W = r.imageWidth, H = r.imageHeight;

        // Fixed quantiser parameters (derived from L only -- no image statistics needed)
        r.bitsPerIndex  = Math.max(1, (int) Math.ceil(Math.log(quantLevels) / Math.log(2)));
        r.quantizerStep = 512.0 / quantLevels;   // delta covers [-256, +256) symmetrically

        // 1. Grayscale conversion (not timed -- pre-processing, not part of DPCM)
        r.originalGray = toGrayscale(rgbImage);

        // 2. Encode -- integrated single-pass feed-backward loop (TIMED)
        long t0 = System.nanoTime();
        EncodeResult er = encode(r.originalGray, predictorType, quantLevels, r.quantizerStep, W, H);
        r.encodingTimeNs  = System.nanoTime() - t0;
        r.quantizedIndices = er.indices;

        // 3. Decode -- standalone pass that verifies and produces final reconstructed image (TIMED)
        long t1 = System.nanoTime();
        r.reconstructed = decode(r.quantizedIndices, predictorType, quantLevels, r.quantizerStep, W, H);
        r.decodingTimeNs = System.nanoTime() - t1;

        // 4. Sizes and compression ratio
        r.originalSizeBits = (long) W * H * 8;
        r.encodedSizeBits  = (long) W * H * r.bitsPerIndex;
        r.compressionRatio = (double) r.originalSizeBits / r.encodedSizeBits;

        // 5. Quality metrics
        r.mse = computeMSE(r.originalGray, r.reconstructed, W, H);

        // 6. Write explanation file
        r.explanationFilePath = writeExplanation(r, explanationsDir);

        return r;
    }

    // =========================================================================
    // Integrated Feed-Backward Encoder
    // =========================================================================

    /** Internal result of the encoding pass. */
    private static class EncodeResult {
        int[][] indices;    // quantisation index per pixel [H][W]
    }

    /**
     * Single-pass Feed-Backward DPCM encoder.
     *
     * For every pixel (i, j) in raster order:
     *   predicted    = P( recon )                    // uses RECONSTRUCTED neighbours
     *   error        = original[i][j] - predicted    // raw residual
     *   index        = quantise(error, delta, L)     // uniform mid-rise quantiser
     *   deqError     = dequantise(index, delta)      // centroid of the quantiser bin
     *   recon[i][j]  = clamp(predicted + deqError, 0, 255)   // FEED BACK
     *
     * The critical property: recon[] is updated immediately at step 4, so ALL
     * subsequent predictions use the same context that the decoder will have.
     * This is the closed-loop (feed-backward) architecture.
     */
    private static EncodeResult encode(int[][] original, PredictorType type,
                                        int L, double delta, int W, int H) {
        int[][] indices = new int[H][W];
        int[][] recon   = new int[H][W];   // reconstructed context, updated per pixel

        for (int i = 0; i < H; i++) {
            for (int j = 0; j < W; j++) {
                // Step 1: predict from already-reconstructed neighbours
                int predicted = clamp(predict(recon, i, j, type), 0, 255);

                // Step 2: compute residual
                int error = original[i][j] - predicted;

                // Step 3: quantise residual to index
                int idx = quantise(error, delta, L);
                indices[i][j] = idx;

                // Step 4: dequantise and reconstruct -- FEED BACK into context
                double deqError = dequantise(idx, delta);
                recon[i][j] = clamp((int) Math.round(predicted + deqError), 0, 255);
            }
        }

        EncodeResult er = new EncodeResult();
        er.indices = indices;
        return er;
    }

    // =========================================================================
    // Feed-Backward Decoder
    // =========================================================================

    /**
     * Standalone Feed-Backward DPCM decoder.
     *
     * Receives only the quantisation index stream. Runs the same predictor
     * on its own reconstructed context -- which evolves identically to the
     * encoder's context, so no synchronisation errors occur.
     *
     * For every pixel (i, j) in raster order:
     *   predicted    = P( recon )                // same predictor, same context
     *   deqError     = dequantise(index, delta)  // bin centroid
     *   recon[i][j]  = clamp(predicted + deqError, 0, 255)
     */
    private static int[][] decode(int[][] indices, PredictorType type,
                                   int L, double delta, int W, int H) {
        int[][] recon = new int[H][W];

        for (int i = 0; i < H; i++) {
            for (int j = 0; j < W; j++) {
                int    predicted = clamp(predict(recon, i, j, type), 0, 255);
                double deqError  = dequantise(indices[i][j], delta);
                recon[i][j] = clamp((int) Math.round(predicted + deqError), 0, 255);
            }
        }
        return recon;
    }

    // =========================================================================
    // Predictor  (2-D Feed-Backward -- uses reconstructed neighbours only)
    // =========================================================================

    /**
     * Returns the predicted value for pixel (i, j).
     *
     * Neighbour layout (assignment PDF notation):
     *
     *   B  C  D
     *   A  ?
     *
     *   A = recon[i  ][j-1]   (left)
     *   B = recon[i-1][j-1]   (upper-left)
     *   C = recon[i-1][j  ]   (upper / top)
     *
     * Border pixels default to 0 (equivalent to a black border around the image),
     * which is the standard approach in image DPCM.
     */
    private static int predict(int[][] recon, int i, int j, PredictorType type) {
        int A = (j > 0)           ? recon[i  ][j-1] : 0;
        int B = (i > 0 && j > 0) ? recon[i-1][j-1] : 0;
        int C = (i > 0)           ? recon[i-1][j  ] : 0;

        switch (type) {

            case ORDER_1:
                // Predicted(i,j) = A  [left neighbour]
                return A;

            case ORDER_2:
                // Predicted(i,j) = A + C - B  [bilinear, as given in assignment PDF]
                return A + C - B;

            case ADAPTIVE:
                // MED (Median Edge Detection) adaptive predictor -- assignment PDF:
                //   B <= min(A,C)  ->  predict = max(A,C)  [horizontal edge]
                //   B >= max(A,C)  ->  predict = min(A,C)  [vertical edge]
                //   otherwise      ->  predict = A + C - B [smooth region]
                int minAC = Math.min(A, C);
                int maxAC = Math.max(A, C);
                if      (B <= minAC) return maxAC;
                else if (B >= maxAC) return minAC;
                else                 return A + C - B;

            default:
                return A;
        }
    }

    // =========================================================================
    // Symmetric Mid-Rise Uniform Quantiser
    // =========================================================================

    /**
     * Quantises residual  e  to bin index  k in [0, L-1].
     *
     * Covers [-256, +256) symmetrically:
     *   delta = 512 / L
     *   k     = floor( (e + 256) / delta )   clipped to [0, L-1]
     *
     * Fixed and a-priori -- decoder needs only L (or equivalently delta) to reconstruct.
     */
    private static int quantise(int error, double delta, int L) {
        int k = (int) Math.floor((error + 256.0) / delta);
        return clamp(k, 0, L - 1);
    }

    /**
     * De-quantises index  k  to the bin centroid (best estimate of original residual).
     *   e^ = (k + 0.5) * delta - 256
     */
    private static double dequantise(int k, double delta) {
        return (k + 0.5) * delta - 256.0;
    }

    // =========================================================================
    // Metrics
    // =========================================================================

    public static double computeMSE(int[][] original, int[][] reconstructed, int W, int H) {
        double sum = 0.0;
        for (int i = 0; i < H; i++)
            for (int j = 0; j < W; j++) {
                double d = original[i][j] - reconstructed[i][j];
                sum += d * d;
            }
        return sum / ((double) W * H);
    }

    public static double computePSNR(double mse) {
        if (mse == 0.0) return Double.POSITIVE_INFINITY;
        return 10.0 * Math.log10(255.0 * 255.0 / mse);
    }

    // =========================================================================
    // Image I/O Utilities
    // =========================================================================

    /** ITU-R BT.601 luma: Y = 0.299*R + 0.587*G + 0.114*B */
    public static int[][] toGrayscale(BufferedImage img) {
        int W = img.getWidth(), H = img.getHeight();
        int[][] gray = new int[H][W];
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int rgb = img.getRGB(x, y);
                int rr  = (rgb >> 16) & 0xFF;
                int gg  = (rgb >>  8) & 0xFF;
                int bb  =  rgb        & 0xFF;
                gray[y][x] = (int) Math.round(0.299*rr + 0.587*gg + 0.114*bb);
            }
        return gray;
    }

    /** Converts a grayscale pixel array back to a displayable/saveable BufferedImage. */
    public static BufferedImage toBufferedImage(int[][] gray, int W, int H) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int v = clamp(gray[y][x], 0, 255);
                img.setRGB(x, y, (0xFF << 24) | (v << 16) | (v << 8) | v);
            }
        return img;
    }

    /**
     * Saves the reconstructed image as BMP.
     * @return absolute path of the saved file, or null on failure.
     */
    public static String saveReconstructedImage(CompressionResult r, String outputDir) {
        try {
            Files.createDirectories(Paths.get(outputDir));
            String base = r.sourceFileName.replaceAll("\\.[^.]+$", "");
            String name = base + "_recon_" + r.predictorType.name()
                        + "_L" + r.quantizationLevels + ".bmp";
            File out = new File(outputDir, name);
            ImageIO.write(toBufferedImage(r.reconstructed, r.imageWidth, r.imageHeight), "PNG", out);
            return out.getAbsolutePath();
        } catch (IOException e) {
            System.err.println("saveReconstructedImage: " + e.getMessage());
            return null;
        }
    }

    // =========================================================================
    // Explanation File Generator
    // =========================================================================

    private static String writeExplanation(CompressionResult r, String explanationsDir) {
        try {
            Files.createDirectories(Paths.get(explanationsDir));
            String base = r.sourceFileName.replaceAll("\\.[^.]+$", "");
            String ts   = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            String name = base + "_" + r.predictorType.name()
                        + "_L" + r.quantizationLevels + "_" + ts + ".txt";
            File out = new File(explanationsDir, name);

            int    W           = r.imageWidth;
            int    H           = r.imageHeight;
            double psnr        = computePSNR(r.mse);
            long   totalNs     = r.encodingTimeNs + r.decodingTimeNs;
            double spaceSaving = (1.0 - 1.0 / r.compressionRatio) * 100.0;

            StringBuilder sb = new StringBuilder();

            banner(sb, "DPCM COMPRESSION EXPLANATION");
            kv(sb, "Generated",
               LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            kv(sb, "Course",
               "DSAI 325 - Introduction to Information Theory, Spring 2026");

            // ── 1. Input Metadata ─────────────────────────────────────────────
            section(sb, "1. INPUT IMAGE METADATA");
            kv(sb, "File Name",      r.sourceFileName);
            kv(sb, "Dimensions",     W + " x " + H + " pixels");
            kv(sb, "Total Pixels",   fmt(W * (long) H));
            kv(sb, "Color Type",     "RGB (3 channels x 8 bits = 24 bpp)");
            kv(sb, "Raw RGB Size",   fmtBits((long) W * H * 24) + "  ->  " + fmtSize((long) W * H * 3));

            // ── 2. Grayscale Conversion ───────────────────────────────────────
            section(sb, "2. GRAYSCALE CONVERSION");
            line(sb, "  Formula : ITU-R BT.601 luma  Y = 0.299*R + 0.587*G + 0.114*B");
            line(sb, "  Each pixel reduced to one 8-bit integer in [0, 255].");
            line(sb, "  (Not timed -- pre-processing step, not part of DPCM algorithm.)");
            kv(sb, "Grayscale Raw Size",
               fmtBits(r.originalSizeBits) + "  ->  " + fmtSize(r.originalSizeBits / 8));

            // ── 3. Predictor ──────────────────────────────────────────────────
            section(sb, "3. PREDICTOR CONFIGURATION");
            kv(sb, "Predictor Type", r.predictorType.displayName);
            line(sb, "");
            line(sb, "  Neighbour layout (assignment PDF notation):");
            line(sb, "    B  C  D");
            line(sb, "    A  ?");
            line(sb, "    A = recon[i][j-1]   (left)");
            line(sb, "    B = recon[i-1][j-1] (upper-left)");
            line(sb, "    C = recon[i-1][j]   (upper)");
            line(sb, "  Border pixels default to 0 (black border convention).");
            line(sb, "");
            switch (r.predictorType) {
                case ORDER_1:
                    line(sb, "  Formula: Predicted(i,j) = A = recon[i][j-1]");
                    line(sb, "  Uses only the immediately-left reconstructed neighbour.");
                    line(sb, "  Best suited for images with dominant horizontal correlation.");
                    break;
                case ORDER_2:
                    line(sb, "  Formula: Predicted(i,j) = A + C - B");
                    line(sb, "         = recon[i][j-1] + recon[i-1][j] - recon[i-1][j-1]");
                    line(sb, "  2-D bilinear predictor exploiting both horizontal and vertical");
                    line(sb, "  correlation simultaneously.");
                    break;
                case ADAPTIVE:
                    line(sb, "  Formula: MED (Median Edge Detection) adaptive predictor:");
                    line(sb, "    if B <= min(A,C)  ->  Predicted = max(A,C)  [horizontal edge]");
                    line(sb, "    if B >= max(A,C)  ->  Predicted = min(A,C)  [vertical edge]");
                    line(sb, "    otherwise         ->  Predicted = A + C - B [smooth region]");
                    line(sb, "  Dynamically selects prediction based on detected edge direction,");
                    line(sb, "  minimising residual energy across different image structures.");
                    break;
            }

            // ── 4. Quantiser ──────────────────────────────────────────────────
            section(sb, "4. UNIFORM SCALAR QUANTISER  (fixed, symmetric mid-rise)");
            kv(sb, "Levels L",        String.valueOf(r.quantizationLevels));
            kv(sb, "Bits per Index",  r.bitsPerIndex + "  <- ceil(log2(" + r.quantizationLevels + "))");
            kv(sb, "Step Size  delta",
               String.format("%.6f  <- 512 / %d", r.quantizerStep, r.quantizationLevels));
            line(sb, "");
            line(sb, "  Residuals for 8-bit pixels span [-255, +255].");
            line(sb, "  The quantiser covers [-256, +256) symmetrically (delta = 512/L),");
            line(sb, "  making it FIXED a-priori -- decoder needs only L, not image statistics.");
            line(sb, "");
            line(sb, "  Quantise:    k = floor( (error + 256) / delta )   clipped to [0, L-1]");
            line(sb, "  De-quantise: e^ = (k + 0.5) * delta - 256         (bin centroid)");
            line(sb, "");
            int show = Math.min(6, r.quantizationLevels);
            line(sb, "  Bin centroids (first " + show + "):");
            for (int k = 0; k < show; k++) {
                double c = (k + 0.5) * r.quantizerStep - 256.0;
                line(sb, String.format("    k=%3d  ->  e^ = %+8.3f", k, c));
            }
            if (r.quantizationLevels > show)
                line(sb, "    ... (" + (r.quantizationLevels - show) + " more bins)");

            // ── 5. Feed-Backward Encoding ─────────────────────────────────────
            section(sb, "5. FEED-BACKWARD DPCM ENCODING  (single integrated pass)");
            line(sb, "  Scan: raster order -- row 0 to H-1, column 0 to W-1.");
            line(sb, "  For each pixel (i,j):");
            line(sb, "    [1] predicted   = P( recon[i][j-1], recon[i-1][j-1], recon[i-1][j] )");
            line(sb, "    [2] error       = original[i][j] - predicted");
            line(sb, "    [3] index       = floor( (error + 256) / delta )  clipped to [0,L-1]");
            line(sb, "    [4] deqError    = (index + 0.5) * delta - 256");
            line(sb, "    [5] recon[i][j] = clamp( predicted + deqError, 0, 255 )  <-- FEED BACK");
            line(sb, "    [6] store index in bitstream");
            line(sb, "");
            line(sb, "  KEY: Step [5] updates recon[] BEFORE the next pixel is processed.");
            line(sb, "  All future predictions use reconstructed (not original) values,");
            line(sb, "  making this a TRUE closed-loop feed-backward system.");
            kv(sb, "Encoding Time",
               String.format("%.3f ms  (%,d ns)", r.encodingTimeNs / 1e6, r.encodingTimeNs));

            // ── 6. Feed-Backward Decoding ─────────────────────────────────────
            section(sb, "6. FEED-BACKWARD DPCM DECODING  (standalone pass)");
            line(sb, "  Input: only the stream of quantisation indices.");
            line(sb, "  The decoder maintains its own recon[] array.");
            line(sb, "  For each pixel (i,j):");
            line(sb, "    [1] predicted   = P( recon[i][j-1], recon[i-1][j-1], recon[i-1][j] )");
            line(sb, "    [2] deqError    = (index[i][j] + 0.5) * delta - 256");
            line(sb, "    [3] recon[i][j] = clamp( predicted + deqError, 0, 255 )");
            line(sb, "");
            line(sb, "  The decoder's recon[] evolves identically to the encoder's recon[],");
            line(sb, "  so both are always in sync. This eliminates the error-accumulation");
            line(sb, "  problem seen in Feed-Forward DPCM (lecture PDF, Section 3.2).");
            kv(sb, "Decoding Time",
               String.format("%.3f ms  (%,d ns)", r.decodingTimeNs / 1e6, r.decodingTimeNs));

            // ── 7. Size & Compression ─────────────────────────────────────────
            section(sb, "7. SIZE ANALYSIS & COMPRESSION RATIO");
            kv(sb, "Original  (8 bpp grayscale)",
               fmtBits(r.originalSizeBits) + "  ->  " + fmtSize(r.originalSizeBits / 8));
            kv(sb, "Encoded   (" + r.bitsPerIndex + " bpp indices)",
               fmtBits(r.encodedSizeBits) + "  ->  " + fmtSize(r.encodedSizeBits / 8));
            kv(sb, "Compression Ratio",
               String.format("%.4f : 1   (= 8 / %d)", r.compressionRatio, r.bitsPerIndex));
            kv(sb, "Space Saving",  String.format("%.2f%%", spaceSaving));
            line(sb, "");
            line(sb, "  Note: The quantiser parameters (delta, L) are fixed from L alone");
            line(sb, "  and require only a few bytes of header -- negligible at image scale.");

            // ── 8. Quality Metrics ────────────────────────────────────────────
            section(sb, "8. RECONSTRUCTION QUALITY METRICS");
            kv(sb, "MSE  (Mean Squared Error)",
               String.format("%.6f  (lower = better)", r.mse));
            kv(sb, "PSNR (Peak Signal-to-Noise Ratio)",
               Double.isInfinite(psnr)
                   ? "infinity dB  (lossless -- perfect reconstruction)"
                   : String.format("%.4f dB", psnr));
            line(sb, "");
            line(sb, "  PSNR quality scale:");
            line(sb, "    > 40 dB  ->  Excellent (distortion imperceptible)");
            line(sb, "    30-40 dB ->  Good      (minor visible artefacts)");
            line(sb, "    20-30 dB ->  Acceptable (visible quantisation noise)");
            line(sb, "    < 20 dB  ->  Poor       (significant distortion)");
            if (!Double.isInfinite(psnr)) {
                String q = psnr > 40 ? "Excellent" : psnr > 30 ? "Good"
                         : psnr > 20 ? "Acceptable" : "Poor";
                line(sb, "");
                line(sb, String.format("  >> This run: %s  (PSNR = %.2f dB)", q, psnr));
            }

            // ── 9. Timing ─────────────────────────────────────────────────────
            section(sb, "9. TIMING PROFILE  (critical algorithm functions only)");
            line(sb, "  Grayscale conversion excluded (pre-processing, not DPCM).");
            kv(sb, "Encoding (predict+residual+quantise+reconstruct)",
               String.format("%.3f ms", r.encodingTimeNs / 1e6));
            kv(sb, "Decoding (predict+dequantise+reconstruct)",
               String.format("%.3f ms", r.decodingTimeNs / 1e6));
            kv(sb, "Total Algorithm Time",
               String.format("%.3f ms", totalNs / 1e6));
            kv(sb, "Throughput",
               String.format("%.2f Mpx/s", (W * (double) H) / (totalNs / 1e9) / 1e6));

            // ── 10. Summary ───────────────────────────────────────────────────
            section(sb, "10. RUN SUMMARY");
            line(sb, "  +-------------------------------------------------------------------+");
            line(sb, sfmt("  |  %-22s : %-40s|", "File",         r.sourceFileName));
            line(sb, sfmt("  |  %-22s : %-40s|", "Dimensions",   W + " x " + H));
            line(sb, sfmt("  |  %-22s : %-40s|", "Predictor",    r.predictorType.name()));
            line(sb, sfmt("  |  %-22s : %-40s|", "Levels L",     r.quantizationLevels));
            line(sb, sfmt("  |  %-22s : %-40s|", "Step delta",   String.format("%.4f", r.quantizerStep)));
            line(sb, sfmt("  |  %-22s : %-40s|", "Bits/pixel",   r.bitsPerIndex));
            line(sb, sfmt("  |  %-22s : %-40s|", "MSE",          String.format("%.6f", r.mse)));
            line(sb, sfmt("  |  %-22s : %-40s|", "PSNR",
                          Double.isInfinite(psnr) ? "infinity dB"
                                                  : String.format("%.4f dB", psnr)));
            line(sb, sfmt("  |  %-22s : %-40s|", "Comp. Ratio",
                          String.format("%.4f : 1", r.compressionRatio)));
            line(sb, sfmt("  |  %-22s : %-40s|", "Space Saving",
                          String.format("%.2f%%", spaceSaving)));
            line(sb, sfmt("  |  %-22s : %-40s|", "Total Time",
                          String.format("%.3f ms", totalNs / 1e6)));
            line(sb, "  +-------------------------------------------------------------------+");
            line(sb, "");
            line(sb, "=".repeat(72));

            try (PrintWriter pw = new PrintWriter(new FileWriter(out))) {
                pw.print(sb);
            }
            return out.getAbsolutePath();

        } catch (IOException e) {
            System.err.println("writeExplanation: " + e.getMessage());
            return null;
        }
    }

    // =========================================================================
    // Explanation Formatting Helpers
    // =========================================================================

    private static void banner(StringBuilder sb, String title) {
        sb.append("=".repeat(72)).append('\n');
        sb.append("  ").append(title).append('\n');
        sb.append("=".repeat(72)).append('\n');
    }

    private static void section(StringBuilder sb, String title) {
        sb.append('\n')
          .append("-- ").append(title).append(' ')
          .append("-".repeat(Math.max(0, 68 - title.length())))
          .append('\n');
    }

    private static void line(StringBuilder sb, String text) {
        sb.append(text).append('\n');
    }

    private static void kv(StringBuilder sb, String key, String value) {
        sb.append(String.format("  %-42s: %s%n", key, value));
    }

    private static String sfmt(String fmt, Object... args) {
        return String.format(fmt, args);
    }

    private static String fmt(long n) {
        return String.format("%,d", n);
    }

    private static String fmtBits(long bits) {
        return String.format("%,d bits", bits);
    }

    private static String fmtSize(long bytes) {
        if (bytes >= 1_048_576) return String.format("%.2f MB", bytes / 1_048_576.0);
        if (bytes >= 1_024)     return String.format("%,d KB",  bytes / 1_024);
        return                         String.format("%,d B",   bytes);
    }

    // =========================================================================
    // Utility
    // =========================================================================

    public static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}