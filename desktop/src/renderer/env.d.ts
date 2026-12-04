import type {YoinksApi} from '../preload/index.js'

declare global {
  interface Window {
    yoinks: YoinksApi
  }
}
