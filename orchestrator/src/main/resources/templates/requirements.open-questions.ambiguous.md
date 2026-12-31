- Q: Should expiry be an absolute timestamp supplied per link, or a TTL measured from creation?
  WHY: An absolute timestamp is a column set at creation; a TTL is a policy applied at read time,
  and the two produce different method signatures and different stored state.
- Q: What should a request for an expired link return - 404, or 410 Gone?
  WHY: Determines whether this reuses the existing not-found exception or needs a new exception and
  a new mapping in the global exception handler.
- Q: Are expired links purged, or retained so their click analytics still resolve?
  WHY: Purging needs a scheduled job and loses history; retaining needs every read path to filter
  on expiry, including the cached redirect path.
