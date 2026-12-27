package com.enjoyrent.transport;

public final class Housing {
    private Housing() {}
    public record Request(long owner,long proof,String address) {}
    public record Permit(long applicationId,long verifiedOwner,Long existing) {}
    public record Link(long applicationId,long owner,long propertyId) {}
}
