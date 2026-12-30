package org.adempiere.test;

import java.io.ByteArrayOutputStream;
import java.io.InvalidClassException;
import java.io.ObjectOutputStream;
import java.util.HashMap;

import org.compiere.util.Secure;

/**
 * Standalone regression probe for nested HashMap keys.
 * Run with bounded stack and heap settings, for example {@code -Xss1m -Xmx64m}.
 */
public final class SecureNestedKeyRegression
{
	private SecureNestedKeyRegression ()
	{
	}

	public static void main (String[] args) throws Exception
	{
		assertAccepted ("flat map", flatMap ());
		assertAccepted ("empty map", new HashMap<String, String> ());
		assertSharedStringsAccepted ();
		assertRejected ("cyclic nested key", cyclicPayload ());
		assertRejected ("shared acyclic nested key", sharedAcyclicPayload ());
		System.out.println ("Flat, empty and shared-String maps passed; cyclic and shared acyclic nested keys were rejected.");
	}

	private static HashMap<String, String> flatMap ()
	{
		HashMap<String, String> input = new HashMap<String, String> ();
		input.put ("key", "value");
		return input;
	}

	private static void assertAccepted (String name, HashMap<String, String> input) throws Exception
	{
		HashMap<String, String> decoded = Secure.deserializeHashMap (serialize (input));
		if (decoded == null || !input.equals (decoded))
			throw new AssertionError (name + " did not round-trip");
	}

	private static void assertSharedStringsAccepted () throws Exception
	{
		String shared = new String ("shared");
		HashMap<String, String> input = new HashMap<String, String> ();
		input.put ("first", shared);
		input.put ("second", shared);
		HashMap<String, String> decoded = Secure.deserializeHashMap (serialize (input));
		if (decoded == null || !input.equals (decoded))
			throw new AssertionError ("shared-String map did not round-trip");
		if (decoded.get ("first") != decoded.get ("second"))
			throw new AssertionError ("shared String identity was not preserved");
	}

	private static byte[] cyclicPayload () throws Exception
	{
		HashMap<Object, Object> root = new HashMap<Object, Object> ();
		HashMap<Object, Object> cyclic = new HashMap<Object, Object> ();
		// Hash the key while it is empty, then create the self-reference.
		root.put (cyclic, "rootValue");
		cyclic.put (cyclic, "self");
		return serialize (root);
	}

	private static byte[] sharedAcyclicPayload () throws Exception
	{
		HashMap<Object, Object> root = new HashMap<Object, Object> ();
		HashMap<Object, Object> parent = root;
		for (int level = 0; level < 4; level++)
		{
			HashMap<Object, Object> nested = new HashMap<Object, Object> ();
			// Hash the new key while it is empty; sharing it as a value is safe.
			parent.put (nested, "value");
			parent.put ("shared", nested);
			parent = nested;
		}
		return serialize (root);
	}

	private static byte[] serialize (Object value) throws Exception
	{
		ByteArrayOutputStream bytes = new ByteArrayOutputStream ();
		try (ObjectOutputStream output = new ObjectOutputStream (bytes))
		{
			output.writeObject (value);
		}
		return bytes.toByteArray ();
	}

	private static void assertRejected (String name, byte[] payload) throws Exception
	{
		try
		{
			Secure.deserializeHashMap (payload);
		}
		catch (InvalidClassException expected)
		{
			return;
		}
		throw new AssertionError (name + " was not rejected with InvalidClassException");
	}
}
