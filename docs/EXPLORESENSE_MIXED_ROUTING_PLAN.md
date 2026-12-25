# ExploreSense V0.3 — mixed per-leg routing

## Existing engine constraints
Router and RouterType have five matching JNI values. RoutingManager::SetRouterImpl builds RulerRouter or IndexRouter plus AbsentRegionsFinder and installs one RoutingSettings instance. BuildRoute sends one Checkpoints calculation through AsyncRouter. Route stores a single router name/settings; GetSubrouteSettings repeats these. RulerRouter contains synthetic duplicated subroutes, so one native subroute cannot be assumed to equal one waypoint leg. InsertRoute styles all subroutes using m_currentRouterType and handles transit/vehicle warnings globally. FollowRoute and RoutingSession rebuild, matching and turn interpretation depend on the global mode. Existing saved route marks do not contain per-leg modes.

## Implemented foundation
MixedRoutePlan stores an immutable ordered request, stable waypoint IDs, five explicit modes and revision. Only unchanged directed endpoint IDs/coordinates retain their mode after edits. New, split, merged and reversed legs are unassigned and cannot be submitted as ready. It is not a running router or a user-visible mixed-route control. Stable IDs must be associated with an editable draft, not native array indices.

## Integration sequence
1. Add separate planning-only native request/result path. Request revision, concrete coordinates (snapshot current position), ordered points, mode per leg, validated route bounds and distinct adjacent endpoints. Map mode names explicitly to the existing RouterType at JNI; do not renumber. Keep existing single-mode planning and persistence untouched.
2. Factor router construction from SetRouterImpl into a factory usable without mutating RoutingSession, last-used mode, active route or marks. Audit IndexRouter data source and traffic cache lifetime/thread safety. Reuse AsyncRouter cancellation/progress/missing-region logic or an equivalent owned worker with one generation token. No callbacks for stale revisions. Ruler legs need no downloaded road maps.
3. Build adjacent pairs independently. Keep geometry, native distances, times, warnings, altitude validity and missing-map status per leg. Never replace failed road/transit segments with straight lines; ruler time is unknown. Show snapping discontinuities, avoid counting shared endpoints twice, no invented connectors.
4. Dedicated mixed planning preview with per-leg styling and separate lifecycle, cleared on edits/cancel. Add planner UI with explicit mode selection and Build only after calculation and preview work. Until then no mixed navigation Start action.
5. For actual following extend native per-subroute mode/settings, leg-to-subroute mapping, current/remaining-leg rebuild, matching, transit/vehicle UI, turn semantics and saved route format together. Do not treat ruler or unsupported transit legs as conventional turn-by-turn navigation.
6. Verify all five original modes; mixed ruler/walking, bicycle/vehicle, transit/ruler, snapping, missing maps, cancellation, stale revision, insertion/deletion/reordering, antimeridian, missing altitude/ETA, recreation and migration. No intermediate APK build without user request.

Native mixed execution has not yet been implemented. This checkpoint intentionally preserves single-mode routing.

### Mixed request model validation

Standalone JDK 21 harness passed 36/36 assertions on exact source blob 0943d794eb06526772302cb56793dd0719863c12: uniform and mixed mode selection, immutable state, revision, insertion/deletion/reversal, changed coordinates, unchanged directed legs, invalid IDs/inputs and dateline normalization. Full native/Android build, JNI, UI and device checks not run. Next concrete task: isolated native router factory and per-leg execution (planning-only), before exposing mixed route controls. See EXPLORESENSE_MIXED_ROUTING_PLAN.md. No build trigger.

## Native mixed-route worker foundation and portability

User approved keeping potential desktop portability in mind, especially native Linux AppImage, without diverting current Android development. Prefer platform-neutral C++ for shared new engines, narrow JNI/UI adapters, compatible data formats; preserve Qt desktop target. No desktop build or UI port now. Label route analysis bearing explicitly as azimuth in EN/RU.

Extracted RoutingManager::CreateRouterComponents from SetRouterImpl; existing router construction/settings installation preserved, factory returns independent router and offline missing-region finder without changing active session. Added platform-neutral C++ MixedRouteRequest/Result and synchronous CalculateMixedRoute worker primitive: validates finite Mercator coordinates, modes, noncoincident adjacent endpoints and <=64 legs; calculates each using separately created components, no adjustment to existing route, joins offline finder, reports missing maps/failures separately, keeps native geometry per leg, no synthetic road fallback or ruler ETA/altitude. Result has revision and cancellation; no new thread, no UI/JNI dispatch, no active navigation integration. Factory currently private; owner lifecycle and map access concurrency must be solved before invoking against real map data. Registered three native tests (ruler, missing factory, invalid/cancel); not compiled or run. Next: owned cancellable planning worker, callback lifecycle, per-leg mode selection and preview, then following. No build triggered.
