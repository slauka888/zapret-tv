// Alternate public hostname for the primary diagnostics Worker.
// Keep this as a transparent internal Service Binding forwarder only.
export default {
  async fetch(request, env) {
    return env.ORIGIN.fetch(request);
  }
};
