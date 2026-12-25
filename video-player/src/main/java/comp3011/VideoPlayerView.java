// Builds the JavaFX video surface, toolbar and playback controls.

/*
 * Starter code supplied for Adelaide University COMP3011 Assignment 2.
 * Students are free to modify this file for assessment purposes.
 * 
 * Authors:
 *   1. Simon Ratcliffe, in collaboration with GPT-5.6 Terra
 *   2. <student name and student number insert here upon modification>
 *
 * Copyright 2026 Simon Ratcliffe
 */
package comp3011;

import java.util.List;
import java.util.function.Consumer;

import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;

/**
 * The view part of the video player model-view-controller architecture.
 *
 * <p>
 * This is the JavaFX presentation layer for the video player. It builds the
 * scene graph containing the video surface, playback controls, status display,
 * and tooltips. It exposes controls and display-update methods for
 * {@link VideoPlayerController}, but contains no playback logic (which all
 * lives in the controller).
 * </p>
 */
public class VideoPlayerView {
	private static final int ICON_SIZE = 28;
	private static final Color CONTROL_ICON_COLOR = Color.web("#e5edf7");
	private static final PseudoClass SUBTITLES_ON = PseudoClass.getPseudoClass("subtitles-on");
	private static final List<EffectOption> OLD_FILM = List.of(
			EffectOption.BLACK_AND_WHITE, EffectOption.SCRATCH, EffectOption.DUST, EffectOption.VIGNETTE);

	private final ImageView imageView = new ImageView();
	private final Label statusLabel = new Label("No video loaded");
	private final Label tooltipLabel = new Label();
	private final Pane tooltipLayer = new Pane();
	private final StackPane videoPane;
	private final StackPane root;
	private final Button startOverButton;
	private final Button backFiveButton;
	private final Button pausePlayButton;
	private final Button forwardFiveButton;
	private final Button stopButton;
	private final Button audioButton;
	private final Button subtitleButton;
	private final MenuButton effectsButton = new MenuButton("Effects");

	public VideoPlayerView() {
		imageView.setPreserveRatio(true);
		imageView.setSmooth(false);

		videoPane = new StackPane(imageView);
		videoPane.setStyle("-fx-background-color: black;");
		videoPane.setMinSize(0, 0);
		videoPane.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
		imageView.fitWidthProperty().bind(videoPane.widthProperty());
		imageView.fitHeightProperty().bind(videoPane.heightProperty());

		startOverButton = iconButton(createLoopIcon(false, null));
		backFiveButton = iconButton(createLoopIcon(false, "5"));
		pausePlayButton = iconButton(createPauseIcon());
		forwardFiveButton = iconButton(createLoopIcon(true, "5"));
		stopButton = iconButton(createStopIcon());
		audioButton = iconButton(createAudioIcon(false));
		subtitleButton = iconButton(createSubtitleIcon(false));
		subtitleButton.setAccessibleText("Turn subtitles on");
		effectsButton.getStyleClass().add("effects-button");
		effectsButton.setAccessibleText("Playback effects");

		setPlaybackControlsDisabled(true);

		HBox controls = new HBox(6, startOverButton, backFiveButton, pausePlayButton, forwardFiveButton, stopButton,
				audioButton, subtitleButton, effectsButton, statusLabel);
		controls.getStyleClass().add("glass-toolbar");
		controls.setAlignment(Pos.CENTER_LEFT);
		statusLabel.getStyleClass().add("player-status");
		statusLabel.setMinWidth(0);
		statusLabel.setMaxWidth(Double.MAX_VALUE);
		HBox.setHgrow(statusLabel, Priority.ALWAYS);

		BorderPane content = new BorderPane();
		content.getStyleClass().add("player-shell");
		content.setCenter(videoPane);
		content.setBottom(controls);
		BorderPane.setMargin(controls, new Insets(8, 12, 12, 12));

		configureTooltipLabel();

		root = new StackPane(content, tooltipLayer);
		root.getStylesheets().add(VideoPlayerView.class.getResource("player.css").toExternalForm());
		setButtonTooltips();
	}

	public Parent getRoot() {
		return root;
	}

	public Button getStartOverButton() {
		return startOverButton;
	}

	public Button getBackFiveButton() {
		return backFiveButton;
	}

	public Button getPausePlayButton() {
		return pausePlayButton;
	}

	public Button getForwardFiveButton() {
		return forwardFiveButton;
	}

	public Button getStopButton() {
		return stopButton;
	}

	public Button getAudioButton() {
		return audioButton;
	}

	public Button getSubtitleButton() {
		return subtitleButton;
	}

	void configureEffects(List<EffectOption> launchEffects, Consumer<List<EffectOption>> onChange) {
		List<EffectOption> initial = List.copyOf(launchEffects);
		ToggleGroup choices = new ToggleGroup();
		addEffectChoice("None", List.of(), initial, choices, onChange);
		addEffectChoice("Old film", OLD_FILM, initial, choices, onChange);
		if (initial.size() > 1 && !initial.equals(OLD_FILM)) {
			addEffectChoice("Launch effects", initial, initial, choices, onChange);
		}
		effectsButton.getItems().add(new SeparatorMenuItem());
		for (EffectOption effect : EffectOption.values()) {
			addEffectChoice(effect.label(), List.of(effect), initial, choices, onChange);
		}
	}

	private void addEffectChoice(String label, List<EffectOption> options, List<EffectOption> initial,
			ToggleGroup choices, Consumer<List<EffectOption>> onChange) {
		RadioMenuItem item = new RadioMenuItem(label);
		item.setToggleGroup(choices);
		item.setSelected(options.equals(initial));
		item.setOnAction(_ -> {
			item.setSelected(true);
			onChange.accept(options);
		});
		effectsButton.getItems().add(item);
	}

	boolean isEffectsMenuShowing() {
		return effectsButton.isShowing();
	}

	public void setStatus(String status) {
		statusLabel.setText(status);
	}

	public void setImage(Image image) {
		imageView.setImage(image);
	}

	public void setVideoDisplaySize(double width, double height) {
		videoPane.setPrefSize(width, height);
	}

	public void showPauseAction() {
		pausePlayButton.setGraphic(createPauseIcon());
	}

	public void showPlayAction() {
		pausePlayButton.setGraphic(createPlayIcon());
	}

	public void showAudioEnabled(boolean audioEnabled) {
		audioButton.setGraphic(createAudioIcon(audioEnabled));
	}

	public void showSubtitlesEnabled(boolean enabled) {
		Node icon = createSubtitleIcon(enabled);
		icon.setMouseTransparent(true);
		subtitleButton.setGraphic(icon);
		subtitleButton.pseudoClassStateChanged(SUBTITLES_ON, enabled);
		subtitleButton.setAccessibleText(enabled ? "Turn subtitles off" : "Turn subtitles on");
	}

	public void setPlaybackControlsDisabled(boolean disabled) {
		startOverButton.setDisable(disabled);
		backFiveButton.setDisable(disabled);
		pausePlayButton.setDisable(disabled);
		forwardFiveButton.setDisable(disabled);
		stopButton.setDisable(disabled);
		audioButton.setDisable(disabled);
		subtitleButton.setDisable(disabled);
		effectsButton.setDisable(disabled);
	}

	// There are a bunch of tooltip handling methods starting from here. We want to
	// use tooltips so that people with
	// mouse/trackpads can learn what the hotkeys are and hopefully just use them
	// instead, because they are easy/fast.
	private void setButtonTooltips() {
		setButtonTooltip(startOverButton, "[HOME]");
		setButtonTooltip(backFiveButton, "[LEFT]");
		setButtonTooltip(pausePlayButton, "[SPACE]");
		setButtonTooltip(forwardFiveButton, "[RIGHT]");
		setButtonTooltip(stopButton, "[ESC]");
		setButtonTooltip(audioButton, "[A]");
		setButtonTooltip(subtitleButton, "Subtitles [S]");
	}

	private void setButtonTooltip(Button button, String text) {
		button.setOnMouseEntered(event -> {
			showTooltip(text, event.getSceneX(), event.getSceneY());
		});
		button.setOnMouseMoved(event -> {
			if (tooltipLabel.isVisible()) {
				moveTooltip(event.getSceneX(), event.getSceneY());
			}
		});
		button.setOnMouseExited(_ -> hideTooltip());
		button.setOnMousePressed(_ -> hideTooltip());
	}

	private void configureTooltipLabel() {
		tooltipLayer.setMouseTransparent(true);
		tooltipLayer.getChildren().add(tooltipLabel);

		tooltipLabel.setVisible(false);
		tooltipLabel.setMouseTransparent(true);
		tooltipLabel.getStyleClass().add("player-tooltip");
	}

	private void showTooltip(String text, double sceneX, double sceneY) {
		tooltipLabel.setText(text);
		tooltipLabel.setVisible(true);
		tooltipLabel.applyCss();
		tooltipLabel.autosize();
		tooltipLayer.toFront();
		tooltipLabel.toFront();
		moveTooltip(sceneX, sceneY);
	}

	private void moveTooltip(double sceneX, double sceneY) {
		Point2D point = tooltipLayer.sceneToLocal(sceneX + 12, sceneY + 16);
		double maxX = Math.max(0, tooltipLayer.getWidth() - tooltipLabel.getWidth() - 2);
		double maxY = Math.max(0, tooltipLayer.getHeight() - tooltipLabel.getHeight() - 2);
		tooltipLabel.relocate(Math.max(0, Math.min(point.getX(), maxX)), Math.max(0, Math.min(point.getY(), maxY)));
	}

	private void hideTooltip() {
		tooltipLabel.setVisible(false);
	}

	private Button iconButton(Node icon) {
		Button button = new Button();
		icon.setMouseTransparent(true);
		button.setGraphic(icon);
		button.getStyleClass().add("transport-button");
		button.setPickOnBounds(true);
		button.setFocusTraversable(false);
		button.setMinSize(42, 36);
		button.setPrefSize(42, 36);
		return button;
	}

	// Decided to hand code icons here instead of using pre-drawn assets/resources,
	// since the icons are simple and
	// universally recognised and this one they will look better on different DPI
	// displays.
	private Node createLoopIcon(boolean clockwise, String text) {
		Pane pane = new Pane();
		pane.setMinSize(ICON_SIZE, ICON_SIZE);
		pane.setPrefSize(ICON_SIZE, ICON_SIZE);
		pane.setMaxSize(ICON_SIZE, ICON_SIZE);

		SVGPath loop = new SVGPath();
		loop.setContent(clockwise ? "M 10 6 " + "C 7 7.5 5 10.5 5 14 " + "C 5 19 9 23 14 23 " + "C 19 23 23 19 23 14 " // ~3/4
																														// circle
																														// bezier
																														// curve
																														// empty
																														// top
																														// right
				: "M 5 14 " + "C 5 19 9 23 14 23 " + "C 19 23 23 19 23 14 " + "C 23 10.5 21 7.5 18 6"); // ~3/4 circle
																										// bezier curve
																										// empty top
																										// right
		loop.setFill(null);
		loop.setStroke(CONTROL_ICON_COLOR);
		loop.setStrokeWidth(2.25);
		loop.setStrokeLineCap(StrokeLineCap.ROUND);

		Polygon arrowHead = clockwise ? new Polygon(18, 5, 11.5, 1.5, 11.5, 8.5)
				: new Polygon(10, 5, 16.5, 1.5, 16.5, 8.5);
		arrowHead.setFill(CONTROL_ICON_COLOR);

		pane.getChildren().addAll(loop, arrowHead);

		if (text != null) {
			Label label = new Label(text);
			label.setAlignment(Pos.CENTER);
			label.setMinSize(ICON_SIZE, ICON_SIZE);
			label.setPrefSize(ICON_SIZE, ICON_SIZE);
			label.setMaxSize(ICON_SIZE, ICON_SIZE);
			label.getStyleClass().add("seek-label");
			label.setMouseTransparent(true);
			pane.getChildren().add(label);
		}

		return pane;
	}

	// Simple two vertical bars 'pause' icon.
	private Canvas createPauseIcon() {
		Canvas canvas = new Canvas(ICON_SIZE, ICON_SIZE);
		GraphicsContext gc = canvas.getGraphicsContext2D();
		gc.setFill(CONTROL_ICON_COLOR);
		gc.fillRect(9, 7, 4, 14);
		gc.fillRect(16, 7, 4, 14);
		return canvas;
	}

	// Simple right facing equilateral triangle 'play' icon.
	private Canvas createPlayIcon() {
		Canvas canvas = new Canvas(ICON_SIZE, ICON_SIZE);
		GraphicsContext gc = canvas.getGraphicsContext2D();
		gc.setFill(CONTROL_ICON_COLOR);
		gc.fillPolygon(new double[] { 10, 10, 21 }, new double[] { 7, 21, 14 }, 3);
		return canvas;
	}

	// Simple square 'stop' icon.
	private Canvas createStopIcon() {
		Canvas canvas = new Canvas(ICON_SIZE, ICON_SIZE);
		GraphicsContext gc = canvas.getGraphicsContext2D();
		gc.setFill(CONTROL_ICON_COLOR);
		gc.fillRect(9, 9, 11, 11);
		return canvas;
	}

	// Kind of speaker looking thing ...
	private Node createAudioIcon(boolean audioEnabled) {
		Pane pane = new Pane();
		pane.setMinSize(ICON_SIZE, ICON_SIZE);
		pane.setPrefSize(ICON_SIZE, ICON_SIZE);
		pane.setMaxSize(ICON_SIZE, ICON_SIZE);

		Polygon speaker = new Polygon(5, 11, 10, 11, 16, 6, 16, 22, 10, 17, 5, 17);
		speaker.setFill(CONTROL_ICON_COLOR);
		pane.getChildren().add(speaker);

		if (audioEnabled) {
			SVGPath innerWave = audioWave("M 18 11 C 20 12.5 20 15.5 18 17");
			SVGPath outerWave = audioWave("M 20.5 8 C 24 11.25 24 16.75 20.5 20");
			pane.getChildren().addAll(innerWave, outerWave);
		} else {
			Line slashDown = audioLine(19, 9, 25, 19);
			Line slashUp = audioLine(25, 9, 19, 19);
			pane.getChildren().addAll(slashDown, slashUp);
		}

		return pane;
	}

	private Node createSubtitleIcon(boolean enabled) {
		Label letters = new Label("CC");
		letters.getStyleClass().add("subtitle-label");
		StackPane icon = new StackPane(letters);
		icon.setPrefSize(ICON_SIZE, ICON_SIZE);

		if (!enabled) {
			Line slash = new Line(0, 0, 17, 15);
			slash.setStroke(Color.web("#9baabd"));
			slash.setStrokeWidth(1.6);
			icon.getChildren().add(slash);
		}
		return icon;
	}

	// Little helper for different radius waves coming out of the speaker.
	private SVGPath audioWave(String content) {
		SVGPath wave = new SVGPath();
		wave.setContent(content);
		wave.setFill(null);
		wave.setStroke(CONTROL_ICON_COLOR);
		wave.setStrokeWidth(2.0);
		wave.setStrokeLineCap(StrokeLineCap.ROUND);
		return wave;
	}

	// Helper to draw a cross over the speaker indicating that we're muted.
	private Line audioLine(double startX, double startY, double endX, double endY) {
		Line line = new Line(startX, startY, endX, endY);
		line.setStroke(CONTROL_ICON_COLOR);
		line.setStrokeWidth(2.0);
		line.setStrokeLineCap(StrokeLineCap.ROUND);
		return line;
	}
}
