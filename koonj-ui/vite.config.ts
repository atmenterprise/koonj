import { defineConfig } from 'vite'
import tailwindcss from '@tailwindcss/vite'

const vendorChunks: [RegExp, string][] = [
  [/[\\/]node_modules[\\/](react|react-dom|scheduler)[\\/]/, 'react'],
  [/[\\/]node_modules[\\/](@radix-ui|@floating-ui|lucide-react)[\\/]/, 'ui'],
  [/[\\/]node_modules[\\/]@tanstack[\\/]/, 'tanstack'],
]

export default defineConfig({
  server: { proxy: {
    '/api/v1': 'http://127.0.0.1:8080',
    '/swagger-ui': 'http://127.0.0.1:8080',
    '/v3/api-docs': 'http://127.0.0.1:8080',
  } },
  plugins: [tailwindcss()],
  build: {
    rollupOptions: {
      output: {
        manualChunks: id => vendorChunks.find(([pattern]) => pattern.test(id))?.[1],
      },
    },
  },
})
