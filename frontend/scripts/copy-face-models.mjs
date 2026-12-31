import { mkdirSync, readdirSync, copyFileSync } from 'node:fs';
import { join } from 'node:path';

const source = 'node_modules/@vladmandic/face-api/model';
const destination = 'public/models/face-api';
const models = ['tiny_face_detector_model', 'face_landmark_68_tiny_model', 'face_recognition_model'];
mkdirSync(destination, { recursive: true });
for (const file of readdirSync(source)) {
  if (models.some(model => file.startsWith(model + '.') || file.startsWith(model + '-'))) {
    copyFileSync(join(source, file), join(destination, file));
  }
}
