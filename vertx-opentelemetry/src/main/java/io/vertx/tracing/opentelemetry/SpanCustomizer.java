/*
 * Copyright (c) 2011-2026 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package io.vertx.tracing.opentelemetry;

import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;

/**
 * Customizes the spans that the Vert.x OpenTelemetry tracer creates, before they are started.
 * <p>
 * The name and the attributes that a customizer sets are visible to the {@code Sampler}. This makes head sampling
 * decisions based on data of the traced request possible.
 * <p>
 * The type of the {@code request} object depends on the Vert.x component that reports the span. For example, the
 * EventBus passes an {@link io.vertx.core.eventbus.Message}, and the HTTP and SQL clients pass their own request
 * objects. Check the type before you use the object.
 * <p>
 * The tracer calls the customizer on the thread that creates the span, often an event-loop thread. Implementations
 * must not block. If a method throws an exception, the tracer logs it and creates the span without the result of
 * this method.
 */
@FunctionalInterface
public interface SpanCustomizer {

  /**
   * Customize a span before it is started, for example to add attributes.
   * <p>
   * The tracer calls this method after it sets the attributes that Vert.x reports. Thus an implementation can
   * overwrite these attributes.
   * <p>
   * Implementations must not call {@link SpanBuilder#startSpan()}. The tracer starts the span.
   *
   * @param spanBuilder the builder of the span
   * @param kind the kind of the span
   * @param request the request object, its type depends on the Vert.x component that reports the span
   */
  void customize(SpanBuilder spanBuilder, SpanKind kind, Object request);

  /**
   * Compute the name of a span. The tracer calls this method before it creates the {@link SpanBuilder}.
   * <p>
   * The default implementation returns the operation that Vert.x reports, for example the HTTP method for HTTP spans.
   * <p>
   * A span name must have a low cardinality. Do not build it from values such as a request URI, which contains path
   * parameters and the query string.
   *
   * @param kind the kind of the span
   * @param operation the operation that Vert.x reports
   * @param request the request object, its type depends on the Vert.x component that reports the span
   * @return the span name, or {@code null} to use the operation
   */
  default String spanName(SpanKind kind, String operation, Object request) {
    return operation;
  }

}
