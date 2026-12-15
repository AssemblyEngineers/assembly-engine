/// Durable records of apply and rollback. A `prepared` receipt fixes the request before submission.
/// A `done` receipt records completion, and its `index` fingerprint records the separate ownership
/// change. A pending index commit can be replayed before receipt recovery.
///
/// An index-only apply records a release and any accompanying confirmations. An unsent rollback
/// reverses an apply's ownership changes when there are no cells to restore. Either can complete
/// without a transaction result. Drift acceptance has its own index record and creates no receipt.
package org.assemblyengine.engine.receipt;
