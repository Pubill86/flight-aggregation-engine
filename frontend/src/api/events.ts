/** Parses the JSON data of a server-sent event; a malformed event is logged and dropped. */
export function eventData<T>(event: Event): T | null {
  try {
    return JSON.parse((event as MessageEvent<string>).data) as T;
  } catch {
    console.warn('dropped a malformed server-sent event', event.type);
    return null;
  }
}
