# DPCM Image Compression — DSAI 325 Assignment 5

## Project Structure

```
root/
├── Logic/
│   └── PredictiveCoding.java   ← All DPCM logic + main entry point
├── Visualization/
│   └── Visualizer.java         ← JavaFX GUI
├── Explanations/               ← Auto-created; holds per-run .txt explanation files
├── Reconstructed/              ← Reconstructed Images
└── README.md
```

## Requirements

| Tool       | Version   |
| ---------- | --------- |
| JDK        | 17+ (LTS) |
| JavaFX SDK | 17+       |

Download JavaFX SDK from https://gluonhq.com/products/javafx/

## Compile

Replace `PATH_TO_FX` with your JavaFX SDK `lib/` directory.

```bash
javac --module-path PATH_TO_FX \
      --add-modules javafx.controls,javafx.swing \
      -d out \
      Logic/PredictiveCoding.java \
      Visualization/Visualizer.java
```

## Run

```bash
java --module-path PATH_TO_FX \
     --add-modules javafx.controls,javafx.swing \
     -cp out \
     Logic.PredictiveCoding
```

## Usage

1. Click **📂 Upload Image** and select any PNG / JPG / BMP image.
2. The left panel instantly shows the grayscale conversion.
3. Select a **Predictor Type**:
   - **Order-1** — uses only the left neighbour
   - **Order-2** — bilinear (left + top − top-left)
   - **Adaptive** — MED edge-detecting predictor
4. Choose the number of **Quantization Levels** (4 – 256).
5. Click **⚙ Compress Image**.
6. The right panel shows the reconstructed image; the metrics bar shows MSE, PSNR,
   compression ratio, storage sizes, and per-function timing.
7. An explanation `.txt` file is saved to the **Explanations** folder automatically.
8. Click **💾 Save Reconstructed** to export the output image.

## Explanation Files

Each compression run generates a timestamped `.txt` file in the `Explanations/` directory
(configurable via the **📁 Change Folder** button). The file documents:

- Input image metadata (dimensions, raw size)
- Grayscale conversion formula
- Predictor configuration and formulas
- Encoding and decoding steps
- Quantization parameters (step size, range, centroids)
- Size analysis and compression ratio
- MSE and PSNR with quality interpretation
- Timing profile for encoding, quantization, and decoding
