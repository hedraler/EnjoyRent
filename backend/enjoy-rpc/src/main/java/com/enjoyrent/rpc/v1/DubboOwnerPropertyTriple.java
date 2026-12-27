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

public final class DubboOwnerPropertyTriple {

    public static final String SERVICE_NAME = OwnerProperty.SERVICE_NAME;

    private static final StubServiceDescriptor serviceDescriptor = new StubServiceDescriptor(SERVICE_NAME, OwnerProperty.class);

    static {
        org.apache.dubbo.rpc.protocol.tri.service.SchemaDescriptorRegistry.addSchemaDescriptor(SERVICE_NAME, Enjoy.getDescriptor());
        StubSuppliers.addSupplier(SERVICE_NAME, DubboOwnerPropertyTriple::newStub);
        StubSuppliers.addSupplier(OwnerProperty.JAVA_SERVICE_NAME,  DubboOwnerPropertyTriple::newStub);
        StubSuppliers.addDescriptor(SERVICE_NAME, serviceDescriptor);
        StubSuppliers.addDescriptor(OwnerProperty.JAVA_SERVICE_NAME, serviceDescriptor);
    }

    @SuppressWarnings("unchecked")
    public static OwnerProperty newStub(Invoker<?> invoker) {
        return new OwnerPropertyStub((Invoker<OwnerProperty>)invoker);
    }

    private static final StubMethodDescriptor readHomesMethod = new StubMethodDescriptor("ReadHomes",
    com.enjoyrent.rpc.v1.OwnerRead.class, com.enjoyrent.rpc.v1.Homes.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(),obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.OwnerRead::parseFrom,
    com.enjoyrent.rpc.v1.Homes::parseFrom);

    private static final StubMethodDescriptor readHomesAsyncMethod = new StubMethodDescriptor("ReadHomes",
    com.enjoyrent.rpc.v1.OwnerRead.class, java.util.concurrent.CompletableFuture.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.OwnerRead::parseFrom,
    com.enjoyrent.rpc.v1.Homes::parseFrom);

    private static final StubMethodDescriptor readHomesProxyAsyncMethod = new StubMethodDescriptor("ReadHomesAsync",
    com.enjoyrent.rpc.v1.OwnerRead.class, com.enjoyrent.rpc.v1.Homes.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.OwnerRead::parseFrom,
    com.enjoyrent.rpc.v1.Homes::parseFrom);

    static{
        serviceDescriptor.addMethod(readHomesMethod);
        serviceDescriptor.addMethod(readHomesProxyAsyncMethod);
    }

    public static class OwnerPropertyStub implements OwnerProperty, Destroyable {
        private final Invoker<OwnerProperty> invoker;

        public OwnerPropertyStub(Invoker<OwnerProperty> invoker) {
            this.invoker = invoker;
        }

        @Override
        public void $destroy() {
              invoker.destroy();
         }

        @Override
        public com.enjoyrent.rpc.v1.Homes readHomes(com.enjoyrent.rpc.v1.OwnerRead request){
            return StubInvocationUtil.unaryCall(invoker, readHomesMethod, request);
        }

        public CompletableFuture<com.enjoyrent.rpc.v1.Homes> readHomesAsync(com.enjoyrent.rpc.v1.OwnerRead request){
            return StubInvocationUtil.unaryCall(invoker, readHomesAsyncMethod, request);
        }

        public void readHomes(com.enjoyrent.rpc.v1.OwnerRead request, StreamObserver<com.enjoyrent.rpc.v1.Homes> responseObserver){
            StubInvocationUtil.unaryCall(invoker, readHomesMethod , request, responseObserver);
        }
    }

    public static abstract class OwnerPropertyImplBase implements OwnerProperty, ServerService<OwnerProperty> {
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
        public CompletableFuture<com.enjoyrent.rpc.v1.Homes> readHomesAsync(com.enjoyrent.rpc.v1.OwnerRead request){
                return CompletableFuture.completedFuture(readHomes(request));
        }

        // This server stream type unary method is <b>only</b> used for generated stub to support async unary method.
        // It will not be called if you are NOT using Dubbo3 generated triple stub and <b>DO NOT</b> implement this method.

        public void readHomes(com.enjoyrent.rpc.v1.OwnerRead request, StreamObserver<com.enjoyrent.rpc.v1.Homes> responseObserver){
            readHomesAsync(request).whenComplete((r, t) -> {
                if (t != null) {
                    responseObserver.onError(t);
                } else {
                    responseObserver.onNext(r);
                    responseObserver.onCompleted();
                }
            });
        }

        @Override
        public final Invoker<OwnerProperty> getInvoker(URL url) {
            PathResolver pathResolver = url.getOrDefaultFrameworkModel()
            .getExtensionLoader(PathResolver.class)
            .getDefaultExtension();
            Map<String, StubMethodHandler<?, ?>> handlers = new HashMap<>();
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/ReadHomes");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/ReadHomesAsync");
            // for compatibility
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/ReadHomes");
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/ReadHomesAsync");
            BiConsumer<com.enjoyrent.rpc.v1.OwnerRead, StreamObserver<com.enjoyrent.rpc.v1.Homes>> readHomesFunc = this::readHomes;
            handlers.put(readHomesMethod.getMethodName(), new UnaryStubMethodHandler<>(readHomesFunc));
            BiConsumer<com.enjoyrent.rpc.v1.OwnerRead, StreamObserver<com.enjoyrent.rpc.v1.Homes>> readHomesAsyncFunc = syncToAsync(this::readHomes);
            handlers.put(readHomesProxyAsyncMethod.getMethodName(), new UnaryStubMethodHandler<>(readHomesAsyncFunc));

            return new StubInvoker<>(this, url, OwnerProperty.class, handlers);
        }

        @Override
        public com.enjoyrent.rpc.v1.Homes readHomes(com.enjoyrent.rpc.v1.OwnerRead request){
            throw unimplementedMethodException(readHomesMethod);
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
