import { defineConfig } from 'vite'

// Read ports from environment or use defaults
const frontendPort = parseInt(process.env.FRONTEND_PORT || '8941')
const backendPort = parseInt(process.env.BACKEND_PORT || '8080')

export default defineConfig({
    root: "kotlin",
    server: {
        host: true,
        port: frontendPort,
        strictPort: true,
        allowedHosts: ["*"],
        proxy: {
            '/api': {
                target: `http://localhost:${backendPort}`,
                rewrite: (path) => path.replace(/^\/api/, ''),
                ws: true,
            }
        }
    },
})
