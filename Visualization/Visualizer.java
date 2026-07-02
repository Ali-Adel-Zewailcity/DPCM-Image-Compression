package Visualization;

import Logic.PredictiveCoding;
import Logic.PredictiveCoding.CompressionResult;
import Logic.PredictiveCoding.PredictorType;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Paths;

/**
 * Visualizer.java
 * DSAI 325 – Introduction to Information Theory
 * Assignment 5: JavaFX GUI for 2-D Feed Backward Predictive Coding (DPCM)
 *
 * Displays:
 *   Left panel   → Original grayscale image
 *   Right panel  → Reconstructed (decompressed) image
 * Controls allow selecting predictor type, quantization levels, and running compression.
 * Metrics panel at the bottom shows MSE, PSNR, compression ratio, sizes, and timing.
 */
public class Visualizer extends Application {

    // =========================================================================
    // State
    // =========================================================================
    private Stage primaryStage;
    private File selectedFile;
    private BufferedImage loadedImage;
    private CompressionResult lastResult;
    private String explanationsDir;

    // =========================================================================
    // Image Views
    // =========================================================================
    private ImageView grayscaleView;
    private ImageView reconstructedView;

    // =========================================================================
    // Controls
    // =========================================================================
    private ComboBox<PredictorType>  predictorCombo;
    private ComboBox<Integer>        quantLevelsCombo;
    private Button                   uploadBtn;
    private Button                   compressBtn;
    private Button                   saveBtn;
    private Label                    statusLabel;

    // =========================================================================
    // Metric Labels
    // =========================================================================
    private Label mseLabel;
    private Label psnrLabel;
    private Label compressionRatioLabel;
    private Label originalSizeLabel;
    private Label encodedSizeLabel;
    private Label spaceSavingLabel;
    private Label encodeTimeLabel;
    private Label decodeTimeLabel;
    private Label totalTimeLabel;
    private Label throughputLabel;
    private Label imageDimsLabel;
    private Label quantStepLabel;
    private Label bitsPerPxLabel;


    // =========================================================================
    // Zoom / Pan (shared across both image panels)
    // =========================================================================
    private double zoomScale  = 1.0;
    private double translateX = 0.0;
    private double translateY = 0.0;
    private double dragStartX, dragStartY;

    // =========================================================================
    // JavaFX Entry Point
    // =========================================================================
    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        this.explanationsDir = Paths.get(System.getProperty("user.dir"), "Explainations").toString();

        stage.setTitle("DSAI 325 — 2-D Feed Backward Predictive Coding (DPCM)");

        BorderPane root = new BorderPane();
        root.setStyle("-fx-background-color: #1e1e2e;");

        root.setTop(buildHeader());
        root.setCenter(buildCenter());
        root.setRight(buildControlPanel());
        root.setBottom(buildMetricsPanel());

        Scene scene = new Scene(root, 1300, 820);
        stage.setScene(scene);
        stage.setMinWidth(1100);
        stage.setMinHeight(720);
        stage.setMaximized(true);
        stage.show();
    }

    // =========================================================================
    // Header
    // =========================================================================
    private VBox buildHeader() {
        Label title = new Label("2-D Feed Backward Predictive Coding  (DPCM)");
        title.setFont(Font.font("Arial", FontWeight.BOLD, 22));
        title.setTextFill(Color.web("#cdd6f4"));

        Label sub = new Label(
                "DSAI 325 · Introduction to Information Theory · Spring 2026  —  Assignment 5");
        sub.setFont(Font.font("Arial", FontPosture.ITALIC, 13));
        sub.setTextFill(Color.web("#a6adc8"));

        VBox header = new VBox(4, title, sub);
        header.setPadding(new Insets(18, 24, 14, 24));
        header.setStyle("-fx-background-color: #181825;"
                + " -fx-border-color: #313244; -fx-border-width: 0 0 1 0;");
        return header;
    }

    // =========================================================================
    // Center: Two image panels (grayscale | reconstructed)
    // =========================================================================
    private HBox buildCenter() {
        grayscaleView    = createImageView();
        reconstructedView = createImageView();

        VBox grayPanel   = makeImagePanel("Original Grayscale",    grayscaleView,    "#89b4fa");
        VBox reconPanel  = makeImagePanel("Reconstructed Image",   reconstructedView, "#f38ba8");

        HBox center = new HBox(20, grayPanel, reconPanel);
        center.setPadding(new Insets(20, 16, 8, 16));
        HBox.setHgrow(grayPanel,  Priority.ALWAYS);
        HBox.setHgrow(reconPanel, Priority.ALWAYS);
        return center;
    }

    private VBox makeImagePanel(String title, ImageView view, String accent) {
        Label lbl = new Label(title);
        lbl.setFont(Font.font("Arial", FontWeight.BOLD, 13));
        lbl.setTextFill(Color.web(accent));
        lbl.setAlignment(Pos.CENTER);
        lbl.setMaxWidth(Double.MAX_VALUE);

        // Clip wrapper to enforce overflow hidden
        StackPane imgWrapper = new StackPane(view);
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(imgWrapper.widthProperty());
        clip.heightProperty().bind(imgWrapper.heightProperty());
        imgWrapper.setClip(clip);

        StackPane imgContainer = new StackPane(imgWrapper);
        imgContainer.setMinHeight(280);
        imgContainer.setStyle(
                "-fx-background-color: #11111b;"
                + " -fx-border-color: " + accent + ";"
                + " -fx-border-width: 1.5;"
                + " -fx-border-radius: 4;"
                + " -fx-background-radius: 4;");

        // --- Zoom ---
        imgContainer.setOnScroll(e -> {
            if (grayscaleView.getImage() == null) return;
            e.consume();
            double factor = e.getDeltaY() > 0 ? 1.1 : 1.0 / 1.1;
            double newScale = zoomScale * factor;
            double cx = imgContainer.getWidth()  / 2;
            double cy = imgContainer.getHeight() / 2;
            double dx = e.getX() - cx;
            double dy = e.getY() - cy;
            double ratio = newScale / zoomScale;
            applyZoomAndPan(newScale,
                    translateX * ratio - dx * (ratio - 1),
                    translateY * ratio - dy * (ratio - 1),
                    imgContainer.getWidth(), imgContainer.getHeight());
        });

        // --- Pan ---
        imgContainer.setOnMouseEntered(e -> {
            if (grayscaleView.getImage() != null)
                imgContainer.setCursor(javafx.scene.Cursor.OPEN_HAND);
        });
        imgContainer.setOnMouseExited(e -> imgContainer.setCursor(javafx.scene.Cursor.DEFAULT));
        imgContainer.setOnMousePressed(e -> {
            if (grayscaleView.getImage() == null) return;
            imgContainer.setCursor(javafx.scene.Cursor.CLOSED_HAND);
            dragStartX = e.getX();
            dragStartY = e.getY();
        });
        imgContainer.setOnMouseDragged(e -> {
            if (grayscaleView.getImage() == null) return;
            applyZoomAndPan(zoomScale,
                    translateX + (e.getX() - dragStartX),
                    translateY + (e.getY() - dragStartY),
                    imgContainer.getWidth(), imgContainer.getHeight());
            dragStartX = e.getX();
            dragStartY = e.getY();
        });
        imgContainer.setOnMouseReleased(e -> {
            if (grayscaleView.getImage() != null)
                imgContainer.setCursor(javafx.scene.Cursor.OPEN_HAND);
        });

        VBox panel = new VBox(8, lbl, imgContainer);
        panel.setAlignment(Pos.TOP_CENTER);
        VBox.setVgrow(imgContainer, Priority.ALWAYS);
        return panel;
    }

    private ImageView createImageView() {
        ImageView iv = new ImageView();
        iv.setPreserveRatio(true);
        iv.setFitWidth(480);
        iv.setFitHeight(340);
        return iv;
    }

    private void applyZoomAndPan(double newScale, double newTx, double newTy,
                                  double cW, double cH) {
        newScale = Math.max(1.0, Math.min(15.0, newScale));
        if (newScale == 1.0) { newTx = 0; newTy = 0; }
        else {
            double w = grayscaleView.getLayoutBounds().getWidth();
            double h = grayscaleView.getLayoutBounds().getHeight();
            double maxTx = Math.max(0, (w * newScale - cW) / 2.0);
            double maxTy = Math.max(0, (h * newScale - cH) / 2.0);
            newTx = Math.max(-maxTx, Math.min(maxTx, newTx));
            newTy = Math.max(-maxTy, Math.min(maxTy, newTy));
        }
        zoomScale  = newScale;
        translateX = newTx;
        translateY = newTy;
        updateView(grayscaleView);
        updateView(reconstructedView);
    }

    private void updateView(ImageView iv) {
        iv.setScaleX(zoomScale);
        iv.setScaleY(zoomScale);
        iv.setTranslateX(translateX);
        iv.setTranslateY(translateY);
    }

    // =========================================================================
    // Right: Controls Panel
    // =========================================================================
    private VBox buildControlPanel() {

        // --- Upload ---
        uploadBtn = new Button("📂  Upload Image");
        styleBtn(uploadBtn, "#89b4fa", "#1e66f5");
        uploadBtn.setMaxWidth(Double.MAX_VALUE);
        uploadBtn.setOnAction(e -> handleUpload());

        // --- Predictor ---
        Label predTitle = new Label("Predictor Type");
        predTitle.setFont(Font.font("Arial", FontWeight.BOLD, 13));
        predTitle.setTextFill(Color.web("#cdd6f4"));

        predictorCombo = new ComboBox<>();
        predictorCombo.getItems().addAll(PredictorType.values());
        predictorCombo.setValue(PredictorType.ORDER_1);
        predictorCombo.setMaxWidth(Double.MAX_VALUE);
        styleCombo(predictorCombo);
        predictorCombo.setDisable(true);

        Label predHint = new Label(
                "ORDER_1: left neighbour only.\n"
                + "ORDER_2: bilinear (left + above - diag).\n"
                + "ADAPTIVE: MED edge-detecting predictor.");
        predHint.setFont(Font.font("Arial", FontPosture.ITALIC, 11));
        predHint.setTextFill(Color.web("#6c7086"));
        predHint.setWrapText(true);

        // --- Quantization Levels ---
        Label quantTitle = new Label("Quantization Levels  (L)");
        quantTitle.setFont(Font.font("Arial", FontWeight.BOLD, 13));
        quantTitle.setTextFill(Color.web("#cdd6f4"));

        quantLevelsCombo = new ComboBox<>();
        quantLevelsCombo.getItems().addAll(4, 8, 16, 32, 64, 128, 256);
        quantLevelsCombo.setValue(16);
        quantLevelsCombo.setMaxWidth(Double.MAX_VALUE);
        styleComboInt(quantLevelsCombo);
        quantLevelsCombo.setDisable(true);

        Label quantHint = new Label("Higher L → better quality, lower compression.");
        quantHint.setFont(Font.font("Arial", FontPosture.ITALIC, 11));
        quantHint.setTextFill(Color.web("#6c7086"));
        quantHint.setWrapText(true);

        // --- Compress ---
        compressBtn = new Button("⚙  Compress Image");
        styleBtn(compressBtn, "#a6e3a1", "#40a02b");
        compressBtn.setMaxWidth(Double.MAX_VALUE);
        compressBtn.setDisable(true);
        compressBtn.setOnAction(e -> handleCompress());

        // --- Save Reconstructed ---
        saveBtn = new Button("💾  Save Reconstructed");
        styleBtn(saveBtn, "#f9e2af", "#df8e1d");
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setDisable(true);
        saveBtn.setOnAction(e -> handleSave());

        // Explanation Directory UI removed

        // --- Status ---
        statusLabel = new Label("Upload an image to begin.");
        statusLabel.setFont(Font.font("Arial", FontPosture.ITALIC, 12));
        statusLabel.setTextFill(Color.web("#f9e2af"));
        statusLabel.setWrapText(true);

        Separator sep1 = sep();
        Separator sep2 = sep();
        Separator sep3 = sep();

        VBox controls = new VBox(12,
                uploadBtn,
                sep1,
                predTitle, predictorCombo, predHint,
                sep2,
                quantTitle, quantLevelsCombo, quantHint,
                compressBtn,
                saveBtn,
                sep3,
                statusLabel);

        controls.setPadding(new Insets(20, 18, 20, 18));
        controls.setMinWidth(240);
        controls.setMaxWidth(280);
        controls.setStyle(
                "-fx-background-color: #181825;"
                + " -fx-border-color: #313244;"
                + " -fx-border-width: 0 0 0 1;");
        return controls;
    }

    // =========================================================================
    // Bottom: Metrics Panel
    // =========================================================================
    private ScrollPane buildMetricsPanel() {
        mseLabel              = metricVal("—");
        psnrLabel             = metricVal("—");
        compressionRatioLabel = metricVal("—");
        spaceSavingLabel      = metricVal("—");
        originalSizeLabel     = metricVal("—");
        encodedSizeLabel      = metricVal("—");
        encodeTimeLabel       = metricVal("—");
        decodeTimeLabel       = metricVal("—");
        totalTimeLabel        = metricVal("—");
        throughputLabel       = metricVal("—");
        imageDimsLabel        = metricVal("—");
        quantStepLabel        = metricVal("—");
        bitsPerPxLabel        = metricVal("—");
 
        GridPane g = new GridPane();
        g.setHgap(26);
        g.setVgap(7);
        g.setPadding(new Insets(14, 24, 16, 24));
        g.setStyle("-fx-background-color: #181825;");
        g.setMinWidth(1500);
 
        // ── Group headers ──────────────────────────────────────────────────
        metricHeader(g, "📊  Quality Metrics",   0,  0);
        metricHeader(g, "🗜  Compression",        3,  0);
        metricHeader(g, "📦  Storage",            6,  0);
        metricHeader(g, "⏱  Timing (ms)",        9,  0);
        metricHeader(g, "ℹ  Image / Quantizer",  12, 0);
 
        // ── Row 1 ──────────────────────────────────────────────────────────
        metricRow(g, "MSE",             mseLabel,              0,  1);
        metricRow(g, "PSNR",            psnrLabel,             1,  1);
        metricRow(g, "Comp. Ratio",     compressionRatioLabel, 3,  1);
        metricRow(g, "Space Saving",    spaceSavingLabel,      4,  1);
        metricRow(g, "Original Size",   originalSizeLabel,     6,  1);
        metricRow(g, "Encoded Size",    encodedSizeLabel,      7,  1);
        // Timing: encoding includes predict+residual+quantise+reconstruct (one integrated pass)
        metricRow(g, "Encode Time",     encodeTimeLabel,       9,  1);
        metricRow(g, "Decode Time",     decodeTimeLabel,       10, 1);
        metricRow(g, "Total Time",      totalTimeLabel,        11, 1);
        metricRow(g, "Throughput",      throughputLabel,       12, 1);
        metricRow(g, "Dimensions",      imageDimsLabel,        13, 1);
        metricRow(g, "Quant. Step (Δ)",quantStepLabel,        14, 1);
        metricRow(g, "Bits / Pixel",    bitsPerPxLabel,        15, 1);
 
        // ── Vertical separators between groups ────────────────────────────
        for (int col : new int[]{2, 5, 8}) {
            Separator s = new Separator(Orientation.VERTICAL);
            s.setStyle("-fx-background-color: #313244;");
            g.add(s, col, 0, 1, 2);
        }
 
        ScrollPane sp = new ScrollPane(g);
        sp.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.setFitToHeight(true);
        sp.setPannable(true);
        sp.setStyle("-fx-background-color: #181825; -fx-background: #181825;"
                + " -fx-border-color: #313244; -fx-border-width: 1 0 0 0;");
        sp.setOnScroll(e -> {
            if (e.getDeltaY() != 0) {
                double delta = e.getDeltaY();
                double max   = sp.getHmax(), min = sp.getHmin();
                sp.setHvalue(Math.max(min, Math.min(max,
                        sp.getHvalue() - (delta / g.getWidth()) * 2)));
                e.consume();
            }
        });
        return sp;
    }

    // =========================================================================
    // Handlers
    // =========================================================================
    private void handleUpload() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Select an Image");
        fc.setInitialDirectory(new File(System.getProperty("user.dir")));
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Image Files",
                        "*.png","*.jpg","*.jpeg","*.bmp","*.gif","*.tiff"),
                new FileChooser.ExtensionFilter("All Files","*.*"));
        File file = fc.showOpenDialog(primaryStage);
        if (file == null) return;

        try {
            BufferedImage img = ImageIO.read(file);
            if (img == null) { showError("Cannot read image: " + file.getName()); return; }

            loadedImage  = img;
            selectedFile = file;
            lastResult   = null;

            // Show grayscale preview immediately
            int[][] gray = PredictiveCoding.toGrayscale(img);
            BufferedImage grayBuf = PredictiveCoding.toBufferedImage(gray, img.getWidth(), img.getHeight());
            grayscaleView.setImage(toFXImage(grayBuf));
            reconstructedView.setImage(null);
            clearMetrics();

            // Reset zoom
            zoomScale = 1.0; translateX = 0; translateY = 0;
            updateView(grayscaleView); updateView(reconstructedView);

            predictorCombo.setDisable(false);
            quantLevelsCombo.setDisable(false);
            compressBtn.setDisable(false);
            saveBtn.setDisable(true);

            setStatus("Loaded: " + file.getName()
                    + "  (" + img.getWidth() + " × " + img.getHeight() + " px)"
                    + "\nAdjust parameters and compress.", "#a6e3a1");

        } catch (Exception ex) {
            showError("Error loading image: " + ex.getMessage());
        }
    }

    private void handleCompress() {
        if (loadedImage == null) { showError("Upload an image first."); return; }

        PredictorType predictor = predictorCombo.getValue();
        int quantLevels         = quantLevelsCombo.getValue();

        compressBtn.setDisable(true);
        uploadBtn.setDisable(true);
        saveBtn.setDisable(true);
        setStatus("Compressing…  ("
                + predictor.name() + ", L=" + quantLevels + ")", "#f9e2af");

        String srcName = selectedFile.getName();
        String expDir  = explanationsDir;

        Task<CompressionResult> task = new Task<>() {
            @Override
            protected CompressionResult call() {
                return PredictiveCoding.compress(loadedImage, predictor, quantLevels, srcName, expDir);
            }
        };

        task.setOnSucceeded(e -> {
            lastResult = task.getValue();
            Platform.runLater(() -> {
                updateUIWithResult(lastResult);
                compressBtn.setDisable(false);
                uploadBtn.setDisable(false);
                saveBtn.setDisable(false);
                setStatus("Done!\nPredictor=" + predictor.name()
                        + "\nL=" + quantLevels,
                        "#a6e3a1");
            });
        });

        task.setOnFailed(e -> {
            Throwable ex = task.getException();
            showError("Compression failed: " + (ex != null ? ex.getMessage() : "unknown"));
            compressBtn.setDisable(false);
            uploadBtn.setDisable(false);
        });

        Thread t = new Thread(task, "dpcm-compress");
        t.setDaemon(true);
        t.start();
    }

    private void handleSave() {
        if (lastResult == null) return;
        File dir = new File(System.getProperty("user.dir"), "Reconstructed");
        if (!dir.exists()) dir.mkdirs();

        String path = PredictiveCoding.saveReconstructedImage(lastResult, dir.getAbsolutePath());
        if (path != null)
            setStatus("Reconstructed image saved:\n" + path, "#a6e3a1");
        else
            showError("Could not save image.");
    }

    // Explanation Directory Change Handler removed

    // =========================================================================
    // Update UI after compression
    // =========================================================================
    private void updateUIWithResult(CompressionResult r) {
        // Images
        BufferedImage reconBuf = PredictiveCoding.toBufferedImage(
                r.reconstructed, r.imageWidth, r.imageHeight);
        reconstructedView.setImage(toFXImage(reconBuf));

        // Also update grayscale view (in case it was cleared)
        BufferedImage grayBuf = PredictiveCoding.toBufferedImage(
                r.originalGray, r.imageWidth, r.imageHeight);
        grayscaleView.setImage(toFXImage(grayBuf));

        // Quality
        double psnr = PredictiveCoding.computePSNR(r.mse);
        mseLabel.setText(String.format("%.4f", r.mse));
        psnrLabel.setText(Double.isInfinite(psnr)
                ? "∞ dB" : String.format("%.2f dB", psnr));

        // Colour-code PSNR
        if (Double.isInfinite(psnr) || psnr > 40)
            psnrLabel.setTextFill(Color.web("#a6e3a1"));
        else if (psnr > 30)
            psnrLabel.setTextFill(Color.web("#f9e2af"));
        else
            psnrLabel.setTextFill(Color.web("#f38ba8"));

        // Compression
        compressionRatioLabel.setText(String.format("%.3f : 1", r.compressionRatio));
        double spaceSaving = (1.0 - 1.0 / r.compressionRatio) * 100;
        spaceSavingLabel.setText(String.format("%.1f%%", spaceSaving));

        // Storage
        originalSizeLabel.setText(formatBits(r.originalSizeBits));
        encodedSizeLabel.setText(formatBits(r.encodedSizeBits));

        // Timing  (quantisation is merged into the encoding pass — one integrated loop)
        long totalNs = r.encodingTimeNs + r.decodingTimeNs;
        encodeTimeLabel.setText(String.format("%.3f ms", r.encodingTimeNs / 1_000_000.0));
        decodeTimeLabel.setText(String.format("%.3f ms", r.decodingTimeNs / 1_000_000.0));
        totalTimeLabel.setText( String.format("%.3f ms", totalNs          / 1_000_000.0));
        double mpxPerSec = (r.imageWidth * (double) r.imageHeight)
                         / (totalNs / 1_000_000_000.0) / 1_000_000.0;
        throughputLabel.setText(String.format("%.2f Mpx/s", mpxPerSec));
 
        // Image / quantiser info
        imageDimsLabel.setText(r.imageWidth + " \u00d7 " + r.imageHeight + " px");
        quantStepLabel.setText(String.format("\u0394=%.4f  (L=%d)",
                r.quantizerStep, r.quantizationLevels));
        bitsPerPxLabel.setText(r.bitsPerIndex + " bpp  (from " + r.quantizationLevels + " levels)");
    }

    private void clearMetrics() {
        for (Label l : new Label[]{
                mseLabel, psnrLabel, compressionRatioLabel,
                originalSizeLabel, encodedSizeLabel, spaceSavingLabel,
                encodeTimeLabel, decodeTimeLabel, totalTimeLabel,
                throughputLabel, imageDimsLabel, quantStepLabel, bitsPerPxLabel}) {
            l.setText("\u2014");
            l.setTextFill(Color.web("#cdd6f4"));
        }
    }

    // =========================================================================
    // Helpers & Styling
    // =========================================================================
    private static WritableImage toFXImage(BufferedImage buf) {
        int w = buf.getWidth(), h = buf.getHeight();
        WritableImage wi = new WritableImage(w, h);
        PixelWriter pw = wi.getPixelWriter();
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                pw.setArgb(x, y, 0xFF000000 | (buf.getRGB(x, y) & 0x00FFFFFF));
        return wi;
    }

    private static String formatBits(long bits) {
        long bytes = bits / 8;
        if (bytes >= 1_048_576)
            return String.format("%.2f MB  (%,d bits)", bytes / 1_048_576.0, bits);
        if (bytes >= 1_024)
            return String.format("%,d KB  (%,d bits)", bytes / 1024, bits);
        return String.format("%,d B  (%,d bits)", bytes, bits);
    }

    private void styleBtn(Button btn, String hoverColor, String normalColor) {
        String base = "-fx-background-color: " + normalColor
                + "; -fx-text-fill: #1e1e2e; -fx-font-weight: bold;"
                + " -fx-font-size: 13px; -fx-background-radius: 5; -fx-cursor: hand;";
        String hover = "-fx-background-color: " + hoverColor
                + "; -fx-text-fill: #1e1e2e; -fx-font-weight: bold;"
                + " -fx-font-size: 13px; -fx-background-radius: 5; -fx-cursor: hand;";
        btn.setStyle(base);
        btn.setOnMouseEntered(e -> btn.setStyle(hover));
        btn.setOnMouseExited(e  -> btn.setStyle(base));
    }

    private <T> void styleCombo(ComboBox<T> combo) {
        combo.setStyle("-fx-background-color: #313244; -fx-text-fill: #cdd6f4;");
        combo.setButtonCell(new ListCell<>() {
            @Override protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.toString());
                setTextFill(Color.web("#cdd6f4"));
                setStyle("-fx-background-color: #313244;");
            }
        });
        combo.setCellFactory(lv -> new ListCell<>() {
            @Override protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setStyle("-fx-background-color: #313244;"); }
                else {
                    setText(item.toString());
                    setTextFill(Color.web("#cdd6f4"));
                    setStyle("-fx-background-color: #313244;");
                    setOnMouseEntered(e -> setStyle("-fx-background-color: #45475a;"));
                    setOnMouseExited(e  -> setStyle("-fx-background-color: #313244;"));
                }
            }
        });
    }

    private void styleComboInt(ComboBox<Integer> combo) { styleCombo(combo); }

    private Separator sep() {
        Separator s = new Separator();
        s.setStyle("-fx-background-color: #313244;");
        return s;
    }

    private void metricHeader(GridPane g, String text, int col, int row) {
        Label l = new Label(text);
        l.setFont(Font.font("Arial", FontWeight.BOLD, 12));
        l.setTextFill(Color.web("#89b4fa"));
        g.add(l, col, row);
    }

    private void metricRow(GridPane g, String name, Label val, int col, int row) {
        Label n = new Label(name + ": ");
        n.setFont(Font.font("Arial", 12));
        n.setTextFill(Color.web("#a6adc8"));
        HBox cell = new HBox(4, n, val);
        cell.setAlignment(Pos.CENTER_LEFT);
        g.add(cell, col, row);
    }

    private Label metricVal(String text) {
        Label l = new Label(text);
        l.setFont(Font.font("Arial", FontWeight.BOLD, 12));
        l.setTextFill(Color.web("#cdd6f4"));
        return l;
    }

    private void setStatus(String msg, String colorHex) {
        Platform.runLater(() -> {
            statusLabel.setText(msg);
            statusLabel.setTextFill(Color.web(colorHex));
        });
    }

    private void showError(String msg) {
        setStatus("⚠  " + msg, "#f38ba8");
    }

    // =========================================================================
    // Main (alternate entry if running the Visualizer directly)
    // =========================================================================
    public static void main(String[] args) {
        launch(args);
    }
}

