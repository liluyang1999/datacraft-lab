package com.example.datacraft.desktop.service;

/** An action the app itself declined; the message is a sentence written for the user. */
public final class Declined extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  public Declined(String sentence) {
    super(sentence);
  }
}
