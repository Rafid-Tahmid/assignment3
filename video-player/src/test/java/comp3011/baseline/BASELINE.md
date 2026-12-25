<!-- Records where the single-thread comparison code came from and what was kept. -->

This is the Part 1 playback model at commit `263f23b`, before worker integration.
It retains the supplied single-threaded scheduling, decoding, conversion, controls
and pacing, with the completed Part 1 ordered effect selection. This is not an
untouched starter executable or a recreated processing loop.

Only the package, class/constructor/helper names, necessary imports and isolation
headers were changed. The original audio helper is retained here as
`SingleThreadAudioPlayer`; production `AudioPlayer` no longer contains the old
sample-conversion code. Current effects, metadata classes, JavaFX/JavaCV and view are shared
by both comparison paths. The generated comparison input is silent; the baseline
constructs SingleThreadAudioPlayer but never opens a device. This test does not compare audio.

The baseline is compiled only as test code. It cannot be selected by the released
application. The comparison starts each path in a separate JVM, so stateful effect
instance counters begin identically. Tests must keep these baseline scheduling
methods unchanged unless intentionally establishing a different baseline.

Original model SHA-256 (UTF-8 Git text): `d2deafb49126d9bf13cf65c565da1d487fb858755a5b9b02c570cc8df9b95820`.
The hand-in includes this file and baseline source; Git history is not needed to run
the test.

Original audio helper SHA-256 (UTF-8 Git text): `b33fba0a205799b284d91969cf79ba2a04b66c82ff0accd4b2a35bef089d3d34`. Its device/conversion methods are unchanged.
