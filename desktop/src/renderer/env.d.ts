import type {AntoineApi} from '../preload/index.js'

declare global {
  interface Window {
    antoine: AntoineApi
  }
}
