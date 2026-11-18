import react from '@vitejs/plugin-react-swc'
import {defineConfig, loadEnv} from 'vite'

// https://vite.dev/config/
export default defineConfig(({mode}) => ({
  plugins: [react()],
  server: {
    // Proxy Orbital's API (REST, SSE and WebSockets) through the dev server, so there's no CORS
    proxy: {
      '/api': {
        target: loadEnv(mode, process.cwd(), 'VITE_').VITE_ORBITAL_URL ?? 'http://localhost:9022',
        changeOrigin: true,
        ws: true,
      },
    },
  },
  css: {
    modules: {
      generateScopedName: '[local]__[hash:base64:5]'
    }
  }
}))
