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

public final class DubboBusinessReadsTriple {

    public static final String SERVICE_NAME = BusinessReads.SERVICE_NAME;

    private static final StubServiceDescriptor serviceDescriptor = new StubServiceDescriptor(SERVICE_NAME, BusinessReads.class);

    static {
        org.apache.dubbo.rpc.protocol.tri.service.SchemaDescriptorRegistry.addSchemaDescriptor(SERVICE_NAME, Enjoy.getDescriptor());
        StubSuppliers.addSupplier(SERVICE_NAME, DubboBusinessReadsTriple::newStub);
        StubSuppliers.addSupplier(BusinessReads.JAVA_SERVICE_NAME,  DubboBusinessReadsTriple::newStub);
        StubSuppliers.addDescriptor(SERVICE_NAME, serviceDescriptor);
        StubSuppliers.addDescriptor(BusinessReads.JAVA_SERVICE_NAME, serviceDescriptor);
    }

    @SuppressWarnings("unchecked")
    public static BusinessReads newStub(Invoker<?> invoker) {
        return new BusinessReadsStub((Invoker<BusinessReads>)invoker);
    }

    private static final StubMethodDescriptor queryMethod = new StubMethodDescriptor("Query",
    com.enjoyrent.rpc.v1.BusinessQuery.class, com.enjoyrent.rpc.v1.BusinessReply.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(),obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.BusinessQuery::parseFrom,
    com.enjoyrent.rpc.v1.BusinessReply::parseFrom);

    private static final StubMethodDescriptor queryAsyncMethod = new StubMethodDescriptor("Query",
    com.enjoyrent.rpc.v1.BusinessQuery.class, java.util.concurrent.CompletableFuture.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.BusinessQuery::parseFrom,
    com.enjoyrent.rpc.v1.BusinessReply::parseFrom);

    private static final StubMethodDescriptor queryProxyAsyncMethod = new StubMethodDescriptor("QueryAsync",
    com.enjoyrent.rpc.v1.BusinessQuery.class, com.enjoyrent.rpc.v1.BusinessReply.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.BusinessQuery::parseFrom,
    com.enjoyrent.rpc.v1.BusinessReply::parseFrom);

    static{
        serviceDescriptor.addMethod(queryMethod);
        serviceDescriptor.addMethod(queryProxyAsyncMethod);
    }

    public static class BusinessReadsStub implements BusinessReads, Destroyable {
        private final Invoker<BusinessReads> invoker;

        public BusinessReadsStub(Invoker<BusinessReads> invoker) {
            this.invoker = invoker;
        }

        @Override
        public void $destroy() {
              invoker.destroy();
         }

        @Override
        public com.enjoyrent.rpc.v1.BusinessReply query(com.enjoyrent.rpc.v1.BusinessQuery request){
            return StubInvocationUtil.unaryCall(invoker, queryMethod, request);
        }

        public CompletableFuture<com.enjoyrent.rpc.v1.BusinessReply> queryAsync(com.enjoyrent.rpc.v1.BusinessQuery request){
            return StubInvocationUtil.unaryCall(invoker, queryAsyncMethod, request);
        }

        public void query(com.enjoyrent.rpc.v1.BusinessQuery request, StreamObserver<com.enjoyrent.rpc.v1.BusinessReply> responseObserver){
            StubInvocationUtil.unaryCall(invoker, queryMethod , request, responseObserver);
        }
    }

    public static abstract class BusinessReadsImplBase implements BusinessReads, ServerService<BusinessReads> {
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
        public CompletableFuture<com.enjoyrent.rpc.v1.BusinessReply> queryAsync(com.enjoyrent.rpc.v1.BusinessQuery request){
                return CompletableFuture.completedFuture(query(request));
        }

        // This server stream type unary method is <b>only</b> used for generated stub to support async unary method.
        // It will not be called if you are NOT using Dubbo3 generated triple stub and <b>DO NOT</b> implement this method.

        public void query(com.enjoyrent.rpc.v1.BusinessQuery request, StreamObserver<com.enjoyrent.rpc.v1.BusinessReply> responseObserver){
            queryAsync(request).whenComplete((r, t) -> {
                if (t != null) {
                    responseObserver.onError(t);
                } else {
                    responseObserver.onNext(r);
                    responseObserver.onCompleted();
                }
            });
        }

        @Override
        public final Invoker<BusinessReads> getInvoker(URL url) {
            PathResolver pathResolver = url.getOrDefaultFrameworkModel()
            .getExtensionLoader(PathResolver.class)
            .getDefaultExtension();
            Map<String, StubMethodHandler<?, ?>> handlers = new HashMap<>();
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/Query");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/QueryAsync");
            // for compatibility
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/Query");
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/QueryAsync");
            BiConsumer<com.enjoyrent.rpc.v1.BusinessQuery, StreamObserver<com.enjoyrent.rpc.v1.BusinessReply>> queryFunc = this::query;
            handlers.put(queryMethod.getMethodName(), new UnaryStubMethodHandler<>(queryFunc));
            BiConsumer<com.enjoyrent.rpc.v1.BusinessQuery, StreamObserver<com.enjoyrent.rpc.v1.BusinessReply>> queryAsyncFunc = syncToAsync(this::query);
            handlers.put(queryProxyAsyncMethod.getMethodName(), new UnaryStubMethodHandler<>(queryAsyncFunc));

            return new StubInvoker<>(this, url, BusinessReads.class, handlers);
        }

        @Override
        public com.enjoyrent.rpc.v1.BusinessReply query(com.enjoyrent.rpc.v1.BusinessQuery request){
            throw unimplementedMethodException(queryMethod);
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
