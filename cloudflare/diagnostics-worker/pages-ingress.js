// Cloudflare Pages advanced-mode Worker; forward to the primary diagnostics Worker.
// Keep this endpoint free of credentials, durable storage and report logic.
export default {
  async fetch(request, env) {
    return env.ORIGIN.fetch(request);
  }
};
