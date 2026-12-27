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
package io.vertx.tests.opentelemetry;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.DeliveryOptions;
import io.vertx.core.eventbus.Message;
import io.vertx.core.spi.tracing.SpanKind;
import io.vertx.core.spi.tracing.TagExtractor;
import io.vertx.core.spi.tracing.VertxTracer;
import io.vertx.core.tracing.TracingPolicy;
import io.vertx.junit5.VertxExtension;
import io.vertx.tracing.opentelemetry.OpenTelemetryOptions;
import io.vertx.tracing.opentelemetry.OpenTelemetryTracingFactory;
import io.vertx.tracing.opentelemetry.Operation;
import io.vertx.tracing.opentelemetry.SpanCustomizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.opentelemetry.api.trace.SpanKind.CLIENT;
import static io.opentelemetry.api.trace.SpanKind.CONSUMER;
import static io.opentelemetry.api.trace.SpanKind.PRODUCER;
import static io.opentelemetry.api.trace.SpanKind.SERVER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@ExtendWith(VertxExtension.class)
public class SpanCustomizerTest {

  private static final AttributeKey<String> TENANT_ID = AttributeKey.stringKey("tenant.id");
  private static final AttributeKey<String> VERTX_TAG = AttributeKey.stringKey("vertx.tag");

  private static final TagExtractor<Object> ONE_TAG = new TagExtractor<Object>() {
    @Override
    public int len(Object obj) {
      return 1;
    }

    @Override
    public String name(Object obj, int index) {
      return VERTX_TAG.getKey();
    }

    @Override
    public String value(Object obj, int index) {
      return "from-vertx";
    }
  };

  @RegisterExtension
  static final OpenTelemetryExtension otelTesting = OpenTelemetryExtension.create();

  @SuppressWarnings("unchecked")
  private static VertxTracer<Operation, Operation> tracer(OpenTelemetry openTelemetry, SpanCustomizer customizer) {
    return (VertxTracer<Operation, Operation>) new OpenTelemetryTracingFactory(openTelemetry)
      .withSpanCustomizer(customizer)
      .tracer(new OpenTelemetryOptions());
  }

  private static SpanCustomizer naming(SpanNaming naming) {
    return new SpanCustomizer() {
      @Override
      public void customize(SpanBuilder spanBuilder, io.opentelemetry.api.trace.SpanKind kind, Object request) {
      }

      @Override
      public String spanName(io.opentelemetry.api.trace.SpanKind kind, String operation, Object request) {
        return naming.spanName(kind, operation, request);
      }
    };
  }

  private interface SpanNaming {
    String spanName(io.opentelemetry.api.trace.SpanKind kind, String operation, Object request);
  }

  private static SpanData serverSpan(Vertx vertx, VertxTracer<Operation, Operation> tracer, TagExtractor<Object> tagExtractor) {
    Operation operation = tracer.receiveRequest(vertx.getOrCreateContext(), SpanKind.RPC, TracingPolicy.ALWAYS,
      "the-request", "GET", Collections.emptyList(), tagExtractor);
    assertThat(operation).isNotNull();
    tracer.sendResponse(vertx.getOrCreateContext(), null, operation, null, TagExtractor.empty());
    List<SpanData> spans = otelTesting.getSpans();
    assertThat(spans).hasSize(1);
    return spans.get(0);
  }

  @Test
  public void nameAndAttributesAreVisibleToTheSampler(Vertx vertx) {
    AtomicReference<String> sampledName = new AtomicReference<>();
    AtomicReference<String> sampledValue = new AtomicReference<>();
    Sampler sampler = new Sampler() {
      @Override
      public SamplingResult shouldSample(Context parentContext, String traceId, String name, io.opentelemetry.api.trace.SpanKind spanKind, Attributes attributes, List<LinkData> parentLinks) {
        sampledName.set(name);
        sampledValue.set(attributes.get(TENANT_ID));
        return SamplingResult.recordAndSample();
      }

      @Override
      public String getDescription() {
        return "test-sampler";
      }
    };
    OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
      .setTracerProvider(SdkTracerProvider.builder().setSampler(sampler).build())
      .build();
    VertxTracer<Operation, Operation> tracer = tracer(sdk, new SpanCustomizer() {
      @Override
      public void customize(SpanBuilder spanBuilder, io.opentelemetry.api.trace.SpanKind kind, Object request) {
        spanBuilder.setAttribute(TENANT_ID, (String) request);
      }

      @Override
      public String spanName(io.opentelemetry.api.trace.SpanKind kind, String operation, Object request) {
        return operation + " " + request;
      }
    });

    Operation operation = tracer.receiveRequest(vertx.getOrCreateContext(), SpanKind.RPC, TracingPolicy.ALWAYS,
      "the-tenant", "GET", Collections.emptyList(), TagExtractor.empty());

    assertThat(operation).isNotNull();
    assertThat(sampledName.get()).isEqualTo("GET the-tenant");
    assertThat(sampledValue.get()).isEqualTo("the-tenant");
  }

  @Test
  public void customizerReceivesTheSpanKindAndTheRequest(Vertx vertx) {
    List<String> calls = new ArrayList<>();
    VertxTracer<Operation, Operation> tracer = tracer(otelTesting.getOpenTelemetry(), new SpanCustomizer() {
      @Override
      public void customize(SpanBuilder spanBuilder, io.opentelemetry.api.trace.SpanKind kind, Object request) {
        calls.add("customize " + kind + " " + request);
      }

      @Override
      public String spanName(io.opentelemetry.api.trace.SpanKind kind, String operation, Object request) {
        calls.add("spanName " + kind + " " + operation + " " + request);
        return operation;
      }
    });

    for (SpanKind kind : SpanKind.values()) {
      tracer.receiveRequest(vertx.getOrCreateContext(), kind, TracingPolicy.ALWAYS, "in", "op", Collections.emptyList(), TagExtractor.empty());
      tracer.sendRequest(vertx.getOrCreateContext(), kind, TracingPolicy.ALWAYS, "out", "op", (k, v) -> {
      }, TagExtractor.empty());
    }

    assertThat(calls).containsExactly(
      "spanName " + SERVER + " op in", "customize " + SERVER + " in",
      "spanName " + CLIENT + " op out", "customize " + CLIENT + " out",
      "spanName " + CONSUMER + " op in", "customize " + CONSUMER + " in",
      "spanName " + PRODUCER + " op out", "customize " + PRODUCER + " out");
  }

  @Test
  public void customizerIsAppliedToClientSpans(Vertx vertx) {
    VertxTracer<Operation, Operation> tracer = tracer(otelTesting.getOpenTelemetry(), new SpanCustomizer() {
      @Override
      public void customize(SpanBuilder spanBuilder, io.opentelemetry.api.trace.SpanKind kind, Object request) {
        spanBuilder.setAttribute(TENANT_ID, "42");
      }

      @Override
      public String spanName(io.opentelemetry.api.trace.SpanKind kind, String operation, Object request) {
        return operation + " " + request;
      }
    });

    Operation operation = tracer.sendRequest(vertx.getOrCreateContext(), SpanKind.RPC, TracingPolicy.ALWAYS,
      "the-request", "GET", (k, v) -> {
      }, TagExtractor.empty());

    assertThat(operation).isNotNull();
    tracer.receiveResponse(vertx.getOrCreateContext(), null, operation, null, TagExtractor.empty());

    List<SpanData> spans = otelTesting.getSpans();
    assertThat(spans).hasSize(1);
    assertThat(spans.get(0).getName()).isEqualTo("GET the-request");
    assertThat(spans.get(0).getAttributes().get(TENANT_ID)).isEqualTo("42");
  }

  @Test
  public void lambdaCustomizerKeepsTheOperationAsSpanName(Vertx vertx) {
    SpanData span = serverSpan(vertx, tracer(otelTesting.getOpenTelemetry(),
      (spanBuilder, kind, request) -> spanBuilder.setAttribute(TENANT_ID, "42")), TagExtractor.empty());

    assertThat(span.getName()).isEqualTo("GET");
    assertThat(span.getAttributes().get(TENANT_ID)).isEqualTo("42");
  }

  @Test
  public void customizerCanOverwriteTheAttributesOfVertx(Vertx vertx) {
    SpanData span = serverSpan(vertx, tracer(otelTesting.getOpenTelemetry(),
      (spanBuilder, kind, request) -> spanBuilder.setAttribute(VERTX_TAG, "from-customizer")), ONE_TAG);

    assertThat(span.getAttributes().get(VERTX_TAG)).isEqualTo("from-customizer");
  }

  @Test
  public void operationIsUsedWhenSpanNameReturnsNull(Vertx vertx) {
    SpanData span = serverSpan(vertx, tracer(otelTesting.getOpenTelemetry(), naming((kind, operation, request) -> null)), TagExtractor.empty());

    assertThat(span.getName()).isEqualTo("GET");
  }

  @Test
  public void operationIsUsedWhenSpanNameThrows(Vertx vertx) {
    SpanData span = serverSpan(vertx, tracer(otelTesting.getOpenTelemetry(), naming((kind, operation, request) -> {
      throw new IllegalStateException("boom");
    })), ONE_TAG);

    assertThat(span.getName()).isEqualTo("GET");
    assertThat(span.getAttributes().get(VERTX_TAG)).isEqualTo("from-vertx");
  }

  @Test
  public void spanIsStartedWhenCustomizeThrows(Vertx vertx) {
    SpanData span = serverSpan(vertx, tracer(otelTesting.getOpenTelemetry(), (spanBuilder, kind, request) -> {
      throw new IllegalStateException("boom");
    }), ONE_TAG);

    assertThat(span.getName()).isEqualTo("GET");
    assertThat(span.getAttributes().get(VERTX_TAG)).isEqualTo("from-vertx");
  }

  @Test
  public void customizerReceivesTheEventBusMessage() throws Exception {
    Vertx vertx = Vertx
      .builder()
      .withTracer(new OpenTelemetryTracingFactory(otelTesting.getOpenTelemetry())
        .withSpanCustomizer(new SpanCustomizer() {
          @Override
          public void customize(SpanBuilder spanBuilder, io.opentelemetry.api.trace.SpanKind kind, Object request) {
            if (request instanceof Message) {
              String tenant = ((Message<?>) request).headers().get("tenant");
              if (tenant != null) {
                spanBuilder.setAttribute(TENANT_ID, tenant);
              }
            }
          }

          @Override
          public String spanName(io.opentelemetry.api.trace.SpanKind kind, String operation, Object request) {
            if (request instanceof Message) {
              return operation + " " + ((Message<?>) request).address();
            }
            return operation;
          }
        }))
      .build();
    try {
      vertx.eventBus().consumer("the-address", msg -> msg.reply("pong"));
      DeliveryOptions options = new DeliveryOptions().setTracingPolicy(TracingPolicy.ALWAYS).addHeader("tenant", "acme");
      vertx.eventBus().request("the-address", "ping", options).await(20, TimeUnit.SECONDS);

      await().atMost(20, TimeUnit.SECONDS).untilAsserted(() -> {
        List<SpanData> spans = otelTesting.getSpans();
        assertThat(spans).anySatisfy(span -> {
          assertThat(span.getKind()).isEqualTo(CLIENT);
          assertThat(span.getName()).isEqualTo("send the-address");
          assertThat(span.getAttributes().get(TENANT_ID)).isEqualTo("acme");
        });
        assertThat(spans).anySatisfy(span -> {
          assertThat(span.getKind()).isEqualTo(SERVER);
          assertThat(span.getName()).isEqualTo("send the-address");
          assertThat(span.getAttributes().get(TENANT_ID)).isEqualTo("acme");
        });
      });
    } finally {
      vertx.close().await(20, TimeUnit.SECONDS);
    }
  }
}
