import react from '@vitejs/plugin-react'
import {defineConfig} from 'electron-vite'

export default defineConfig({
  main: {},
  preload: {
    // a sandboxed preload cannot be an ES module
    build: {rollupOptions: {output: {format: 'cjs', entryFileNames: '[name].cjs'}}},
  },
  renderer: {
    plugins: [react()],
    // the shared flow in ../src/lib imports react too; both must get this copy
    resolve: {dedupe: ['react', 'react-dom']},
  },
})
