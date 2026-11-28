package br.com.angatusistemas.voice.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.voice.utils.AudioProbe.Audio;
import br.com.angatusistemas.voice.utils.AudioProbe.Format;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * What the probe says about each format and its length, what it refuses, and that no damaged file makes it fail.
 *
 * @author Angatu Sistemas
 */
class AudioProbeTest {

    @Test
    void readsFormatAndLength() {
        assertAudio(Format.WAV, 2500, AudioSamples.wav(2.5));
        // 100 frames of 1152 samples at 44.1 kHz.
        assertAudio(Format.MP3, 2612, AudioSamples.mp3(100));
        assertAudio(Format.MP3, 2612, AudioSamples.taggedMp3(100));
        assertAudio(Format.FLAC, 3000, AudioSamples.flac(3 * 44100));
        assertAudio(Format.OGG, 4000, AudioSamples.vorbis(4));
        assertAudio(Format.OGG, 4000, AudioSamples.opus(4));
        assertAudio(Format.M4A, 7000, AudioSamples.m4a(7));
    }

    @Test
    void measuresARecordingThatShipsWithTheApp() throws IOException {
        byte[] song = Files.readAllBytes(Path.of("src/main/resources/public/assets/ringtone.mp3"));
        Audio audio = AudioProbe.inspect(song).orElseThrow();
        assertEquals(Format.MP3, audio.format());
        long millis = audio.durationMs().orElseThrow();
        assertTrue(millis > 1_000 && millis < 600_000, "length read: " + millis);
    }

    @Test
    void aFlacThatDoesNotSayItsLengthIsStillAudio() {
        Audio audio = AudioProbe.inspect(AudioSamples.flac(0)).orElseThrow();
        assertEquals(Format.FLAC, audio.format());
        assertTrue(audio.durationMs().isEmpty());
    }

    @Test
    void refusesWhatIsNotOneOfTheAudioFormats() {
        byte[] random = new byte[4096];
        new Random(7).nextBytes(random);
        List<byte[]> others = List.of(new byte[0], new byte[4096], random,
                "só um texto qualquer, nada de áudio".getBytes(StandardCharsets.UTF_8),
                new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R'},
                "RIFF\0\0\0\0AVI LIST".getBytes(StandardCharsets.US_ASCII),
                "RIFF\0\0\0\0WAVE".getBytes(StandardCharsets.US_ASCII),
                AudioSamples.video(),
                // One frame header followed by anything else is a coincidence, not an MP3.
                AudioSamples.join(new byte[] {(byte) 0xFF, (byte) 0xFB, (byte) 0x90, 0}, "x".repeat(900).getBytes(StandardCharsets.US_ASCII)));
        for (byte[] other : others) {
            assertTrue(AudioProbe.inspect(other).isEmpty(), "accepted " + Arrays.toString(Arrays.copyOf(other, Math.min(12, other.length))));
        }
    }

    @Test
    void damagedFilesNeverMakeItFail() {
        List<byte[]> samples = List.of(AudioSamples.wav(0.1), AudioSamples.taggedMp3(3), AudioSamples.flac(44100),
                AudioSamples.vorbis(1), AudioSamples.opus(1), AudioSamples.m4a(1));
        Random random = new Random(42);
        for (byte[] sample : samples) {
            for (int length = 0; length <= Math.min(sample.length, 600); length++) {
                byte[] cut = Arrays.copyOf(sample, length);
                assertDoesNotThrow(() -> AudioProbe.inspect(cut));
            }
            for (int round = 0; round < 20_000; round++) {
                byte[] damaged = Arrays.copyOf(sample, 1 + random.nextInt(sample.length));
                for (int change = random.nextInt(8); change >= 0; change--) {
                    // Headers are where the sizes are, so most of the damage goes there; extremes are what overflows.
                    int at = random.nextInt(random.nextBoolean() ? damaged.length : Math.min(damaged.length, 160));
                    damaged[at] = random.nextBoolean() ? (byte) random.nextInt() : random.nextBoolean() ? (byte) 0xFF : 0;
                }
                assertDoesNotThrow(() -> AudioProbe.inspect(damaged), () -> Arrays.toString(damaged));
            }
        }
    }

    private static void assertAudio(Format format, long millis, byte[] file) {
        Audio audio = AudioProbe.inspect(file).orElseThrow(() -> new AssertionError("refused a " + format));
        assertEquals(format, audio.format());
        assertEquals(millis, audio.durationMs().orElseThrow(), 1, format.name());
    }
}
