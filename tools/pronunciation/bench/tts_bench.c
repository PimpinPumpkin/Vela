// Times a Piper voice through the sherpa-onnx libraries the app ships (the vendored AAR's
// libsherpa-onnx-c-api.so), as a shell binary in /data/local/tmp, so the installed app is never
// touched. Same settings as PiperSynth: noise scales 0.45 and 0.55, one sentence a run.
//
//   tts-bench <voice dir> <lines file> [threads=2] [runs=3] [speed=0.8]
//
// <voice dir> is an unpacked sherpa-onnx Piper voice (one .onnx, tokens.txt, espeak-ng-data).
// <lines file> holds one fragment a line, as PiperSynth hands them to the engine. Prints one row
// per render: run, line, render ms, audio s, real-time factor; then the median and 90th
// percentile render time and the real-time factor over all lines.
#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "sherpa-onnx/c-api/c-api.h"

static double now_s(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec + t.tv_nsec / 1e9;
}

static int cmp_double(const void *a, const void *b) {
  double x = *(const double *)a, y = *(const double *)b;
  return (x > y) - (x < y);
}

int main(int argc, char **argv) {
  if (argc < 3) {
    fprintf(stderr, "usage: %s <voice dir> <lines file> [threads] [runs] [speed]\n", argv[0]);
    return 2;
  }
  const char *dir = argv[1];
  int threads = argc > 3 ? atoi(argv[3]) : 2;
  int runs = argc > 4 ? atoi(argv[4]) : 3;
  float speed = argc > 5 ? (float)atof(argv[5]) : 0.8f;

  char model[1024] = "", tokens[1024], data[1024];
  DIR *d = opendir(dir);
  struct dirent *e;
  while (d && (e = readdir(d)) != NULL) {
    size_t n = strlen(e->d_name);
    if (n > 5 && strcmp(e->d_name + n - 5, ".onnx") == 0) snprintf(model, sizeof model, "%s/%s", dir, e->d_name);
  }
  if (d) closedir(d);
  if (!model[0]) {
    fprintf(stderr, "no .onnx in %s\n", dir);
    return 2;
  }
  snprintf(tokens, sizeof tokens, "%s/tokens.txt", dir);
  snprintf(data, sizeof data, "%s/espeak-ng-data", dir);

  SherpaOnnxOfflineTtsConfig c;
  memset(&c, 0, sizeof c);
  c.model.vits.model = model;
  c.model.vits.tokens = tokens;
  c.model.vits.data_dir = data;
  c.model.vits.noise_scale = 0.45f;
  c.model.vits.noise_scale_w = 0.55f;
  c.model.vits.length_scale = 1.0f;
  c.model.num_threads = threads;
  c.model.provider = "cpu";
  c.max_num_sentences = 1;
  c.silence_scale = 0.2f;

  double t0 = now_s();
  const SherpaOnnxOfflineTts *tts = SherpaOnnxCreateOfflineTts(&c);
  if (!tts) {
    fprintf(stderr, "load failed\n");
    return 1;
  }
  const SherpaOnnxGeneratedAudio *warm = SherpaOnnxOfflineTtsGenerate(tts, " ", 0, 1.0f);
  if (warm) SherpaOnnxDestroyOfflineTtsGeneratedAudio(warm);
  printf("load_ms\t%.0f\tthreads\t%d\n", (now_s() - t0) * 1000, threads);

  FILE *f = fopen(argv[2], "r");
  if (!f) {
    fprintf(stderr, "cannot read %s\n", argv[2]);
    return 2;
  }
  char *lines[4096];
  int count = 0;
  char buf[4096];
  while (count < 4096 && fgets(buf, sizeof buf, f)) {
    buf[strcspn(buf, "\r\n")] = 0;
    if (buf[0]) lines[count++] = strdup(buf);
  }
  fclose(f);

  double *ms = malloc(sizeof(double) * count * runs);
  double total_s = 0, total_audio = 0;
  int k = 0;
  printf("run\tline\trender_ms\taudio_s\trtf\n");
  for (int r = 0; r < runs; r++) {
    for (int i = 0; i < count; i++) {
      double a = now_s();
      const SherpaOnnxGeneratedAudio *audio = SherpaOnnxOfflineTtsGenerate(tts, lines[i], 0, speed);
      double dt = now_s() - a;
      double secs = audio && audio->sample_rate ? (double)audio->n / audio->sample_rate : 0;
      printf("%d\t%d\t%.1f\t%.2f\t%.3f\n", r, i, dt * 1000, secs, secs > 0 ? dt / secs : 0);
      if (audio) SherpaOnnxDestroyOfflineTtsGeneratedAudio(audio);
      ms[k++] = dt * 1000;
      total_s += dt;
      total_audio += secs;
    }
  }
  qsort(ms, k, sizeof(double), cmp_double);
  printf("renders\t%d\tmedian_ms\t%.1f\tp90_ms\t%.1f\trtf\t%.3f\n", k, ms[k / 2], ms[(int)(k * 0.9)],
         total_audio > 0 ? total_s / total_audio : 0);
  SherpaOnnxDestroyOfflineTts(tts);
  return 0;
}
