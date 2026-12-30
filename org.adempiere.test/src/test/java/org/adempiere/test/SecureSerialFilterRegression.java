package org.adempiere.test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.HashMap;

import org.compiere.util.Secure;

/**
 * Standalone regression probe for the JVM-wide serialization filter.
 * Run with {@code -Djdk.serialFilter=maxarray=16}.
 */
public final class SecureSerialFilterRegression
{
	private SecureSerialFilterRegression ()
	{
	}

	public static void main (String[] args) throws Exception
	{
		byte[] payload = serializePayload ();
		assertRawStreamRejects (payload);
		assertSecureRejects (payload);
		System.out.println ("Raw ObjectInputStream and Secure.deserializeHashMap rejected the payload.");
	}

	private static byte[] serializePayload () throws Exception
	{
		HashMap<String, String> input = new HashMap<String, String> ();
		for (int index = 0; index < 20; index++)
			input.put (new String ("key-" + index), new String ("value-" + index));

		ByteArrayOutputStream bytes = new ByteArrayOutputStream ();
		try (ObjectOutputStream output = new ObjectOutputStream (bytes))
		{
			output.writeObject (input);
		}
		return bytes.toByteArray ();
	}

	private static void assertRawStreamRejects (byte[] payload) throws Exception
	{
		try (ObjectInputStream input = new ObjectInputStream (new ByteArrayInputStream (payload)))
		{
			input.readObject ();
			throw new AssertionError ("Raw ObjectInputStream accepted the oversized payload");
		}
		catch (InvalidClassException expected)
		{
			// The JVM-wide maxarray filter rejected the payload.
		}
	}

	private static void assertSecureRejects (byte[] payload) throws Exception
	{
		try
		{
			Secure.deserializeHashMap (payload);
			throw new AssertionError ("Secure.deserializeHashMap accepted the oversized payload");
		}
		catch (InvalidClassException expected)
		{
			// The composed filter must preserve the JVM-wide rejection.
		}
	}
}
