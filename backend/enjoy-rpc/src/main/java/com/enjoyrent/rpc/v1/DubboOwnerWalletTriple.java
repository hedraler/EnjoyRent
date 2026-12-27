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

public final class DubboOwnerWalletTriple {

    public static final String SERVICE_NAME = OwnerWallet.SERVICE_NAME;

    private static final StubServiceDescriptor serviceDescriptor = new StubServiceDescriptor(SERVICE_NAME, OwnerWallet.class);

    static {
        org.apache.dubbo.rpc.protocol.tri.service.SchemaDescriptorRegistry.addSchemaDescriptor(SERVICE_NAME, Enjoy.getDescriptor());
        StubSuppliers.addSupplier(SERVICE_NAME, DubboOwnerWalletTriple::newStub);
        StubSuppliers.addSupplier(OwnerWallet.JAVA_SERVICE_NAME,  DubboOwnerWalletTriple::newStub);
        StubSuppliers.addDescriptor(SERVICE_NAME, serviceDescriptor);
        StubSuppliers.addDescriptor(OwnerWallet.JAVA_SERVICE_NAME, serviceDescriptor);
    }

    @SuppressWarnings("unchecked")
    public static OwnerWallet newStub(Invoker<?> invoker) {
        return new OwnerWalletStub((Invoker<OwnerWallet>)invoker);
    }

    private static final StubMethodDescriptor readBudgetMethod = new StubMethodDescriptor("ReadBudget",
    com.enjoyrent.rpc.v1.OwnerRead.class, com.enjoyrent.rpc.v1.Budget.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(),obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.OwnerRead::parseFrom,
    com.enjoyrent.rpc.v1.Budget::parseFrom);

    private static final StubMethodDescriptor readBudgetAsyncMethod = new StubMethodDescriptor("ReadBudget",
    com.enjoyrent.rpc.v1.OwnerRead.class, java.util.concurrent.CompletableFuture.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.OwnerRead::parseFrom,
    com.enjoyrent.rpc.v1.Budget::parseFrom);

    private static final StubMethodDescriptor readBudgetProxyAsyncMethod = new StubMethodDescriptor("ReadBudgetAsync",
    com.enjoyrent.rpc.v1.OwnerRead.class, com.enjoyrent.rpc.v1.Budget.class, MethodDescriptor.RpcType.UNARY,
    obj -> ((com.google.protobuf.Message) obj).toByteArray(), obj -> ((com.google.protobuf.Message) obj).toByteArray(), com.enjoyrent.rpc.v1.OwnerRead::parseFrom,
    com.enjoyrent.rpc.v1.Budget::parseFrom);

    static{
        serviceDescriptor.addMethod(readBudgetMethod);
        serviceDescriptor.addMethod(readBudgetProxyAsyncMethod);
    }

    public static class OwnerWalletStub implements OwnerWallet, Destroyable {
        private final Invoker<OwnerWallet> invoker;

        public OwnerWalletStub(Invoker<OwnerWallet> invoker) {
            this.invoker = invoker;
        }

        @Override
        public void $destroy() {
              invoker.destroy();
         }

        @Override
        public com.enjoyrent.rpc.v1.Budget readBudget(com.enjoyrent.rpc.v1.OwnerRead request){
            return StubInvocationUtil.unaryCall(invoker, readBudgetMethod, request);
        }

        public CompletableFuture<com.enjoyrent.rpc.v1.Budget> readBudgetAsync(com.enjoyrent.rpc.v1.OwnerRead request){
            return StubInvocationUtil.unaryCall(invoker, readBudgetAsyncMethod, request);
        }

        public void readBudget(com.enjoyrent.rpc.v1.OwnerRead request, StreamObserver<com.enjoyrent.rpc.v1.Budget> responseObserver){
            StubInvocationUtil.unaryCall(invoker, readBudgetMethod , request, responseObserver);
        }
    }

    public static abstract class OwnerWalletImplBase implements OwnerWallet, ServerService<OwnerWallet> {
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
        public CompletableFuture<com.enjoyrent.rpc.v1.Budget> readBudgetAsync(com.enjoyrent.rpc.v1.OwnerRead request){
                return CompletableFuture.completedFuture(readBudget(request));
        }

        // This server stream type unary method is <b>only</b> used for generated stub to support async unary method.
        // It will not be called if you are NOT using Dubbo3 generated triple stub and <b>DO NOT</b> implement this method.

        public void readBudget(com.enjoyrent.rpc.v1.OwnerRead request, StreamObserver<com.enjoyrent.rpc.v1.Budget> responseObserver){
            readBudgetAsync(request).whenComplete((r, t) -> {
                if (t != null) {
                    responseObserver.onError(t);
                } else {
                    responseObserver.onNext(r);
                    responseObserver.onCompleted();
                }
            });
        }

        @Override
        public final Invoker<OwnerWallet> getInvoker(URL url) {
            PathResolver pathResolver = url.getOrDefaultFrameworkModel()
            .getExtensionLoader(PathResolver.class)
            .getDefaultExtension();
            Map<String, StubMethodHandler<?, ?>> handlers = new HashMap<>();
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/ReadBudget");
            pathResolver.addNativeStub( "/" + SERVICE_NAME + "/ReadBudgetAsync");
            // for compatibility
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/ReadBudget");
            pathResolver.addNativeStub( "/" + JAVA_SERVICE_NAME + "/ReadBudgetAsync");
            BiConsumer<com.enjoyrent.rpc.v1.OwnerRead, StreamObserver<com.enjoyrent.rpc.v1.Budget>> readBudgetFunc = this::readBudget;
            handlers.put(readBudgetMethod.getMethodName(), new UnaryStubMethodHandler<>(readBudgetFunc));
            BiConsumer<com.enjoyrent.rpc.v1.OwnerRead, StreamObserver<com.enjoyrent.rpc.v1.Budget>> readBudgetAsyncFunc = syncToAsync(this::readBudget);
            handlers.put(readBudgetProxyAsyncMethod.getMethodName(), new UnaryStubMethodHandler<>(readBudgetAsyncFunc));

            return new StubInvoker<>(this, url, OwnerWallet.class, handlers);
        }

        @Override
        public com.enjoyrent.rpc.v1.Budget readBudget(com.enjoyrent.rpc.v1.OwnerRead request){
            throw unimplementedMethodException(readBudgetMethod);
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
