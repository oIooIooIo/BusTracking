import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig(() => {
  const apiUrl = process.env.VITE_API_URL
  if (!apiUrl) {
    throw new Error('VITE_API_URL must be loaded through scripts/environment')
  }

  // LOCAL uses an absolute API URL. Offline images use a relative URL and Nginx.
  const proxy = /^https?:\/\//.test(apiUrl)
    ? { '^/(?:swagger-ui(?:/|\\.html$)|v3/api-docs(?:/|$)|api/)': new URL(apiUrl).origin }
    : undefined

  return {
    plugins: [react()],
    server: { proxy },
    preview: { proxy },
  }
})
