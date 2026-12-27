/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.enjoyrent.rpc.v1;

import org.apache.dubbo.common.stream.StreamObserver;
import org.apache.dubbo.common.URL;
import org.apache.dubbo.rpc.Invoker;
import org.apache.dubbo.rpc.PathResolver;
import org.apache.dubbo.rpc.RpcException;
import org.apache.dubbo.rpc.ServerService;
import org.apache.dubbo.rpc.TriRpcStatus;
import org.apache.dubbo.rpc.model.MethodDescriptor;
import org.apache.dubbo.rpc.model.ServiceDescriptor;
import org.apache.dubbo.rpc.model.StubMethodDescriptor;
import org.apache.dubbo.rpc.model.StubServiceDescriptor;
import org.apache.dubbo.rpc.service.Destroyable;
import org.apache.dubbo.rpc.stub.BiStreamMethodHandler;
import org.apache.dubbo.rpc.stub.ServerStreamMethodHandler;
import org.apache.dubbo.rpc.stub.StubInvocationUtil;
import org.apache.dubbo.rpc.stub.StubInvoker;
import org.apache.dubbo.rpc.stub.StubMethodHandler;
import org.apache.dubbo.rpc.stub.StubSuppliers;
import org.apache.dubbo.rpc.stub.UnaryStubMethodHandler;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.concurrent.CompletableFuture;

public final class DubboAgentToolsTriple {

    public static final String SERVICE_NAME = AgentTools.SERVICE_NAME;

    private static final StubServiceDescriptor serviceDescriptor = new StubServiceDescriptor(SERVICE_NAME, AgentTools.class);

    static {
        org.apache.dubbo.rpc.protocol.tri.service.SchemaDescriptorRegistry.addSchemaDescriptor(SERVICE_NAME, Enjoy.getDescriptor());
        StubSuppliers.addSupplier(SERVICE_NAME, DubboAgentToolsTriple::newStub);
        StubSuppliers.addSupplier(AgentTools.JAVA_SERVICE_NAME,  DubboAgentToolsTriple::newStub);
        StubSuppliers.addDescriptor(SERVICE_NAME, serviceDescriptor);
        StubSuppliers.addDescriptor(AgentTools.JAVA_SERVICE_NAME, serviceDescriptor);
    }

    @SuppressWarnings("unchecked")
    public static AgentTools newStub(Invoker<?> invoker) {
        return new AgentToolsStub((Invoker<AgentTools>)invoker);
    }

    private static final StubMethodDescriptor readyMethod = new StubMethodDescriptor("Ready",
    com.enjoyrent.rpc.v1.Challenge.class, com.enjoyrent.rpc.v1.Readiness.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(),obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.Challenge::parseFrom,
    com.enjoyrent.rpc.v1.Readiness::parseFrom);

    private static final StubMethodDescriptor readyAsyncMethod = new StubMethodDescriptor("Ready",
    com.enjoyrent.rpc.v1.Challenge.class, java.util.concurrent.CompletableFuture.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.Challenge::parseFrom,
    com.enjoyrent.rpc.v1.Readiness::parseFrom);

    private static final StubMethodDescriptor readyProxyAsyncMethod = new StubMethodDescriptor("ReadyAsync",
    com.enjoyrent.rpc.v1.Challenge.class, com.enjoyrent.rpc.v1.Readiness.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.Challenge::parseFrom,
    com.enjoyrent.rpc.v1.Readiness::parseFrom);

    private static final StubMethodDescriptor readMethod = new StubMethodDescriptor("Read",
    com.enjoyrent.rpc.v1.ToolCall.class, com.enjoyrent.rpc.v1.ToolReply.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(),obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.ToolCall::parseFrom,
    com.enjoyrent.rpc.v1.ToolReply::parseFrom);

    private static final StubMethodDescriptor readAsyncMethod = new StubMethodDescriptor("Read",
    com.enjoyrent.rpc.v1.ToolCall.class, java.util.concurrent.CompletableFuture.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.ToolCall::parseFrom,
    com.enjoyrent.rpc.v1.ToolReply::parseFrom);

    private static final StubMethodDescriptor readProxyAsyncMethod = new StubMethodDescriptor("ReadAsync",
    com.enjoyrent.rpc.v1.ToolCall.class, com.enjoyrent.rpc.v1.ToolReply.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.ToolCall::parseFrom,
    com.enjoyrent.rpc.v1.ToolReply::parseFrom);

    private static final StubMethodDescriptor submitMethod = new StubMethodDescriptor("Submit",
    com.enjoyrent.rpc.v1.ToolCall.class, com.enjoyrent.rpc.v1.ToolReply.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(),obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.ToolCall::parseFrom,
    com.enjoyrent.rpc.v1.ToolReply::parseFrom);

    private static final StubMethodDescriptor submitAsyncMethod = new StubMethodDescriptor("Submit",
    com.enjoyrent.rpc.v1.ToolCall.class, java.util.concurrent.CompletableFuture.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.ToolCall::parseFrom,
    com.enjoyrent.rpc.v1.ToolReply::parseFrom);

    private static final StubMethodDescriptor submitProxyAsyncMethod = new StubMethodDescriptor("SubmitAsync",
    com.enjoyrent.rpc.v1.ToolCall.class, com.enjoyrent.rpc.v1.ToolReply.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.ToolCall::parseFrom,
    com.enjoyrent.rpc.v1.ToolReply::parseFrom);

    static{
        serviceDescriptor.addMethod(readyMethod);
        serviceDescriptor.addMethod(readyProxyAsyncMethod);
        serviceDescriptor.addMethod(readMethod);
        serviceDescriptor.addMethod(readProxyAsyncMethod);
        serviceDescriptor.addMethod(submitMethod);
        serviceDescriptor.addMethod(submitProxyAsyncMethod);
    }

    public static class AgentToolsStub implements AgentTools, Destroyable {
        private final Invoker<AgentTools> invoker;

        public AgentToolsStub(Invoker<AgentTools> invoker) {
            this.invoker = invoker;
        }

        @Override
        public void $destroy() {
              invoker.destroy();
         }

        @Override
        public com.enjoyrent.rpc.v1.Readiness ready(com.enjoyrent.rpc.v1.Challenge request){
            return StubInvocationUtil.unaryCall(invoker, readyMethod, request);
        }

        public CompletableFuture<com.enjoyrent.rpc.v1.Readiness> readyAsync(com.enjoyrent.rpc.v1.Challenge request){
            return StubInvocationUtil.unaryCall(invoker, readyAsyncMethod, request);
        }

        public void ready(com.enjoyrent.rpc.v1.Challenge request, StreamObserver<com.enjoyrent.rpc.v1.Readiness> responseObserver){
            StubInvocationUtil.unaryCall(invoker, readyMethod , request, responseObserver);
        }

        @Override
        public com.enjoyrent.rpc.v1.ToolReply read(com.enjoyrent.rpc.v1.ToolCall request){
            return StubInvocationUtil.unaryCall(invoker, readMethod, request);
        }

        public CompletableFuture<com.enjoyrent.rpc.v1.ToolReply> readAsync(com.enjoyrent.rpc.v1.ToolCall request){
            return StubInvocationUtil.unaryCall(invoker, readAsyncMethod, request);
        }

        public void read(com.enjoyrent.rpc.v1.ToolCall request, StreamObserver<com.enjoyrent.rpc.v1.ToolReply> responseObserver){
            StubInvocationUtil.unaryCall(invoker, readMethod , request, responseObserver);
        }

        @Override
        public com.enjoyrent.rpc.v1.ToolReply submit(com.enjoyrent.rpc.v1.ToolCall request){
            return StubInvocationUtil.unaryCall(invoker, submitMethod, request);
        }

        public CompletableFuture<com.enjoyrent.rpc.v1.ToolReply> submitAsync(com.enjoyrent.rpc.v1.ToolCall request){
            return StubInvocationUtil.unaryCall(invoker, submitAsyncMethod, request);
        }

        public void submit(com.enjoyrent.rpc.v1.ToolCall request, StreamObserver<com.enjoyrent.rpc.v1.ToolReply> responseObserver){
            StubInvocationUtil.unaryCall(invoker, submitMethod , request, responseObserver);
        }
    }

    public static abstract class AgentToolsImplBase implements AgentTools, ServerService<AgentTools> {
        private <T, R> BiConsumer<T, StreamObserver<R>> syncToAsync(java.util.function.Function<T, R> syncFun) {
            return new BiConsumer<T, StreamObserver<R>>() {
                @Override
                public void accept(T t, StreamObserver<R> observer) {
                    try {
                        R ret = syncFun.apply(t);
                        observer.onNext(ret);
                        observer.onCompleted();
                    } catch (Throwable e) {
                        observer.onError(e);
                    }
                }
            };
        }

        @Override
        public CompletableFuture<com.enjoyrent.rpc.v1.Readiness> readyAsync(com.enjoyrent.rpc.v1.Challenge request){
                return CompletableFuture.completedFuture(ready(request));
        }

        @Override
        public CompletableFuture<com.enjoyrent.rpc.v1.ToolReply> readAsync(com.enjoyrent.rpc.v1.ToolCall request){
                return CompletableFuture.completedFuture(read(request));
        }

        @Override
        public CompletableFuture<com.enjoyrent.rpc.v1.ToolReply> submitAsync(com.enjoyrent.rpc.v1.ToolCall request){
                return CompletableFuture.completedFuture(submit(request));
        }

        // This server stream type unary method is <b>only</b> used for generated stub to support async unary method.
        // It will not be called if you are NOT using Dubbo3 generated triple stub and <b>DO NOT</b> implement this method.

        public void ready(com.enjoyrent.rpc.v1.Challenge request, StreamObserver<com.enjoyrent.rpc.v1.Readiness> responseObserver){
            readyAsync(request).whenComplete((r, t) -> {
                if (t != null) {
                    responseObserver.onError(t);
                } else {
                    responseObserver.onNext(r);
                    responseObserver.onCompleted();
                }
            });
        }

        public void read(com.enjoyrent.rpc.v1.ToolCall request, StreamObserver<com.enjoyrent.rpc.v1.ToolReply> responseObserver){
            readAsync(request).whenComplete((r, t) -> {
                if (t != null) {
                    responseObserver.onError(t);
                } else {
                    responseObserver.onNext(r);
                    responseObserver.onCompleted();
                }
            });
        }

        public void submit(com.enjoyrent.rpc.v1.ToolCall request, StreamObserver<com.enjoyrent.rpc.v1.ToolReply> responseObserver){
            submitAsync(request).whenComplete((r, t) -> {
                if (t != null) {
                    responseObserver.onError(t);
                } else {
                    responseObserver.onNext(r);
                    responseObserver.onCompleted();
                }
            });
        }

        @Override
        public final Invoker<AgentTools> getInvoker(URL url) {
            PathResolver pathResolver = url.getOrDefaultFrameworkModel()
            .getExtensionLoader(PathResolver.class)
            .getDefaultExtension();
            Map<String, StubMethodHandler<?, ?>> handlers = new HashMap<>();
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/Ready");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/ReadyAsync");
            // for compatibility
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/Ready");
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/ReadyAsync");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/Read");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/ReadAsync");
            // for compatibility
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/Read");
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/ReadAsync");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/Submit");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/SubmitAsync");
            // for compatibility
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/Submit");
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/SubmitAsync");
            BiConsumer<com.enjoyrent.rpc.v1.Challenge, StreamObserver<com.enjoyrent.rpc.v1.Readiness>> readyFunc = this::ready;
            handlers.put(readyMethod.getMethodName(), new UnaryStubMethodHandler<>(readyFunc));
            BiConsumer<com.enjoyrent.rpc.v1.Challenge, StreamObserver<com.enjoyrent.rpc.v1.Readiness>> readyAsyncFunc = syncToAsync(this::ready);
            handlers.put(readyProxyAsyncMethod.getMethodName(), new UnaryStubMethodHandler<>(readyAsyncFunc));
            BiConsumer<com.enjoyrent.rpc.v1.ToolCall, StreamObserver<com.enjoyrent.rpc.v1.ToolReply>> readFunc = this::read;
            handlers.put(readMethod.getMethodName(), new UnaryStubMethodHandler<>(readFunc));
            BiConsumer<com.enjoyrent.rpc.v1.ToolCall, StreamObserver<com.enjoyrent.rpc.v1.ToolReply>> readAsyncFunc = syncToAsync(this::read);
            handlers.put(readProxyAsyncMethod.getMethodName(), new UnaryStubMethodHandler<>(readAsyncFunc));
            BiConsumer<com.enjoyrent.rpc.v1.ToolCall, StreamObserver<com.enjoyrent.rpc.v1.ToolReply>> submitFunc = this::submit;
            handlers.put(submitMethod.getMethodName(), new UnaryStubMethodHandler<>(submitFunc));
            BiConsumer<com.enjoyrent.rpc.v1.ToolCall, StreamObserver<com.enjoyrent.rpc.v1.ToolReply>> submitAsyncFunc = syncToAsync(this::submit);
            handlers.put(submitProxyAsyncMethod.getMethodName(), new UnaryStubMethodHandler<>(submitAsyncFunc));

            return new StubInvoker<>(this, url, AgentTools.class, handlers);
        }

        @Override
        public com.enjoyrent.rpc.v1.Readiness ready(com.enjoyrent.rpc.v1.Challenge request){
            throw unimplementedMethodException(readyMethod);
        }

        @Override
        public com.enjoyrent.rpc.v1.ToolReply read(com.enjoyrent.rpc.v1.ToolCall request){
            throw unimplementedMethodException(readMethod);
        }

        @Override
        public com.enjoyrent.rpc.v1.ToolReply submit(com.enjoyrent.rpc.v1.ToolCall request){
            throw unimplementedMethodException(submitMethod);
        }

        @Override
        public final ServiceDescriptor getServiceDescriptor() {
            return serviceDescriptor;
        }
        private RpcException unimplementedMethodException(StubMethodDescriptor methodDescriptor) {
            return TriRpcStatus.UNIMPLEMENTED.withDescription(String.format("Method %s is unimplemented",
                "/" + serviceDescriptor.getInterfaceName() + "/" + methodDescriptor.getMethodName())).asException();
        }
    }
}
