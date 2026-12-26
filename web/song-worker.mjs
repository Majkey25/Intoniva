import {engine} from './blood.mjs';
import {analyze} from './song.mjs';

self.onmessage = async ({data}) => {
  try {
    self.postMessage(analyze(await engine(), data[0], data[1]));
  } catch {
    self.postMessage(null);
  }
};
