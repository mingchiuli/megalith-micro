import { computeDiff } from './versionDiff'

self.onmessage = ({ data }: MessageEvent<[string, string]>) => {
  self.postMessage(computeDiff(...data))
}
