package com.enjoyrent.identity.mail;

public interface RegistrationMail {
    void deliver(String address, String code);
}
