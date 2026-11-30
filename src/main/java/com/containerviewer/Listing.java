package com.containerviewer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Check listing is worded by the container, and no two are worded alike: some write a line an item
 * at a time, as "7 x Grimy guam leaf", some write one line of everything, and some put it in a
 * sentence of their own, as "There are twelve pure essence in this pouch." A line is therefore taken
 * apart by its shape rather than by any wording: the number on it is the count, whichever way it is
 * written, and the name is the run of words the wrapping wording leaves behind.
 */
final class Listing
{
	/** What the listing says when there is nothing in there. */
	private static final Pattern NOTHING = Pattern.compile(
		"\\b(?:is|are|was|were) empty\\b"
			+ "|\\b(?:is|are|have|has|holds|contains?) (?:no|none|nothing)\\b"
			+ "|\\bnothing (?:in|inside|stored)\\b"
			+ "|\\bempty!");

	/** Tags the game colours its own words with, which are not part of any name. */
	private static final Pattern TAGS = Pattern.compile("<[^>]*>");

	/** One item from the next. A comma between digits is a thousands comma, not a break. */
	private static final Pattern PARTS = Pattern.compile(";|,(?!\\d)|\\.\\s+");

	private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*");

	/** Punctuation a name is written with, but is not spelled with. */
	private static final String PUNCTUATION = ".,!:;\"'";

	/**
	 * Words a listing wraps a name in. The nouns a container goes by are in here too, so that the
	 * container itself is not read as one of the things it holds.
	 */
	private static final Set<String> FILLER = new HashSet<>(Arrays.asList(
		"a", "an", "and", "are", "as", "at", "be", "but", "by", "can", "contain", "containing",
		"contains", "could", "currently", "each", "following", "for", "free", "from", "full",
		"has", "have", "held", "here", "hold", "holding", "holds", "in", "inside", "into", "is",
		"it", "its", "left", "look", "looking", "more", "no", "none", "nothing", "of", "off",
		"on", "only", "or", "out", "piece", "pieces", "put", "remaining", "room", "see", "seem",
		"shows", "slot", "slots", "so", "some", "space", "spaces", "still", "store", "stored",
		"stores", "that", "the", "their", "then", "there", "these", "they", "this", "those",
		"to", "total", "up", "use", "used", "was", "were", "when", "which", "while", "will",
		"with", "within", "worth", "x", "you", "your", "yours",
		// the words containers are called, which a listing names itself by
		"bag", "barrel", "basket", "box", "kit", "knapsack", "pouch", "pouches", "quiver",
		"sack", "sacks", "bags", "barrels", "baskets", "boxes", "kits", "quivers"));

	/** Numbers written out, which is how some containers write theirs. */
	private static final Map<String, Integer> WORDS = words();

	private Listing()
	{
	}

	/** The message with the game's colouring taken out of it. */
	static String clean(String message)
	{
		return TAGS.matcher(message).replaceAll(" ").trim();
	}

	/** The listed items of a message, one to a part. */
	static String[] parts(String message)
	{
		return PARTS.split(message);
	}

	/** Whether the message is the container saying it has nothing to list. */
	static boolean saysNothing(String message)
	{
		return NOTHING.matcher(message.toLowerCase()).find();
	}

	/** The count on a line, written in digits or in words, or 0 when there is none. */
	static int number(String line)
	{
		Matcher digits = NUMBER.matcher(line);
		if (digits.find())
		{
			return value(digits.group());
		}
		return spelled(line);
	}

	/**
	 * The item a line names, by trying the runs of words the wrapping wording leaves behind, longest
	 * run first, so that a line naming both the container and an item in it reads as the item.
	 */
	static int item(String line, Names names)
	{
		List<String> runs = runs(line);

		for (String run : runs)
		{
			int item = names.of(run);
			if (item != -1)
			{
				return item;
			}

			// a listing counts what it lists, so a name on one is often a plural
			if (run.endsWith("s"))
			{
				item = names.of(run.substring(0, run.length() - 1));
				if (item != -1)
				{
					return item;
				}
			}
		}

		return -1;
	}

	/** The runs of words that are not wording, longest first. */
	private static List<String> runs(String line)
	{
		List<String> runs = new ArrayList<>();
		StringBuilder run = new StringBuilder();

		for (String word : line.split("\\s+"))
		{
			String token = trim(word);

			if (token.isEmpty() || FILLER.contains(token.toLowerCase())
				|| WORDS.containsKey(token.toLowerCase()) || hasDigit(token))
			{
				if (run.length() > 0)
				{
					runs.add(run.toString());
					run.setLength(0);
				}
				continue;
			}

			if (run.length() > 0)
			{
				run.append(' ');
			}
			run.append(token);
		}

		if (run.length() > 0)
		{
			runs.add(run.toString());
		}

		runs.sort((left, right) -> right.length() - left.length());
		return runs;
	}

	private static String trim(String word)
	{
		int start = 0;
		int end = word.length();

		while (start < end && PUNCTUATION.indexOf(word.charAt(start)) >= 0)
		{
			start++;
		}
		while (end > start && PUNCTUATION.indexOf(word.charAt(end - 1)) >= 0)
		{
			end--;
		}

		return word.substring(start, end);
	}

	private static boolean hasDigit(String token)
	{
		for (int i = 0; i < token.length(); i++)
		{
			char c = token.charAt(i);
			if (c >= '0' && c <= '9')
			{
				return true;
			}
		}
		return false;
	}

	/** A number in digits, with the thousands commas the game writes taken out. */
	private static int value(String digits)
	{
		StringBuilder kept = new StringBuilder();
		for (int i = 0; i < digits.length(); i++)
		{
			char c = digits.charAt(i);
			if (c >= '0' && c <= '9')
			{
				kept.append(c);
			}
		}

		if (kept.length() == 0 || kept.length() > 9)
		{
			return 0;
		}
		return Integer.parseInt(kept.toString());
	}

	/** A number written out in words, as "twenty-seven". */
	private static int spelled(String line)
	{
		int total = 0;
		int part = 0;
		boolean any = false;

		for (String word : line.toLowerCase().split("[^a-z]+"))
		{
			Integer value = WORDS.get(word);
			if (value == null)
			{
				continue;
			}

			any = true;
			if (value == 100)
			{
				part = Math.max(part, 1) * 100;
			}
			else if (value == 1000)
			{
				total += Math.max(part, 1) * 1000;
				part = 0;
			}
			else
			{
				part += value;
			}
		}

		return any ? total + part : 0;
	}

	private static Map<String, Integer> words()
	{
		Map<String, Integer> words = new HashMap<>();
		String[] ones = {
			"one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
			"eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
			"eighteen", "nineteen",
		};
		String[] tens = {
			"twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
		};

		for (int i = 0; i < ones.length; i++)
		{
			words.put(ones[i], i + 1);
		}
		for (int i = 0; i < tens.length; i++)
		{
			words.put(tens[i], (i + 2) * 10);
		}

		words.put("fourty", 40);
		words.put("hundred", 100);
		words.put("thousand", 1000);
		return Collections.unmodifiableMap(words);
	}

	/** Looks a listed name up, and says -1 when it is not an item the container holds. */
	interface Names
	{
		int of(String name);
	}
}
