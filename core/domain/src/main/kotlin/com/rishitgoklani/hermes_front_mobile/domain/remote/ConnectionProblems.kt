package com.rishitgoklani.hermes_front_mobile.domain.remote

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Turns a connection exception into a sentence the user can act on. Never includes the exception text, which could quote a request. */
object ConnectionProblems {
    fun explain(error: Throwable, what: String): String = when (error) {
        is LinkFailure -> error.message ?: "$what could not be reached."
        is UnknownHostException -> "The name of $what could not be found. Check the address, and that the phone is on the right network or VPN."
        is SocketTimeoutException -> "$what did not answer in time. Check that the phone and that computer can reach each other (same network, or both on Tailscale)."
        is NoRouteToHostException -> "There is no route to $what. Check the network or VPN, and allow Local network in Phone setup if it is on your own network."
        is ConnectException -> "Nothing accepted the connection for $what. Check that it is running and the port is right."
        is SSLException -> "The secure connection to $what failed: its certificate is not trusted or does not match the name."
        is java.io.IOException -> if (error is TransportRefused) error.message!! else "The connection to $what broke off."
        else -> "$what could not be reached."
    }

    fun kind(error: Throwable): LinkFailureKind = when (error) {
        is LinkFailure -> error.kind
        is TransportRefused -> LinkFailureKind.Refused
        is SSLException -> LinkFailureKind.Certificate
        else -> LinkFailureKind.Network
    }
}

/** The transport rules forbid this address. The message is the reason, written for the user. */
class TransportRefused(reason: String) : java.io.IOException(reason)
